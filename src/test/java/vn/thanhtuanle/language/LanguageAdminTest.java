package vn.thanhtuanle.language;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.thanhtuanle.entity.Language;
import vn.thanhtuanle.oj.common.security.OjJwtDecoders;
import vn.thanhtuanle.support.PostgresTest;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class LanguageAdminTest extends PostgresTest {

    private static final String COMMAND = "/usr/bin/cc {src_path} -o {exe_path}";
    private static final long MB = 1024L * 1024;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired LanguageRepository languages;
    @Autowired JdbcTemplate jdbc;

    private Language compiled;
    private Language interpreted;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM t_admin_audit");
        compiled = languages.save(Language.builder().name("Test compiled").identifier("test-compiled")
                .compileCommand(COMMAND).compileMaxMemory(128 * MB).runCommand("{exe_path}").build());
        interpreted = languages.save(Language.builder().name("Test script").identifier("test-script")
                .runCommand("/usr/bin/x {exe_path}").build());
    }

    @AfterEach
    void clean() {
        languages.deleteAllById(List.of(compiled.getId(), interpreted.getId()));
    }

    private static RequestPostProcessor admin(String... authorities) {
        return jwt().jwt(t -> t.subject("root").claim(OjJwtDecoders.UID_CLAIM, UUID.randomUUID().toString()))
                .authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    private ResultActions update(Language language, Boolean disabled, String command, Long memory) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("disabled", disabled);
        body.put("compileCommand", command);
        body.put("compileMaxMemory", memory);
        body.put("runCommand", "/bin/evil");
        MockHttpServletRequestBuilder request = put("/api/v1/languages/{id}", language.getId());
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))
                .with(admin("language:update")));
    }

    @Test
    void aDisabledLanguageLeavesThePublicListAndStaysInTheAdmins() throws Exception {
        update(compiled, true, COMMAND, 256 * MB).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.disabled").value(true));

        mvc.perform(get("/api/v1/languages")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].identifier", not(hasItem("test-compiled"))));
        mvc.perform(get("/api/v1/languages/all").with(admin("language:update"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].identifier", hasItem("test-compiled")));
        assertThat(jdbc.queryForObject("SELECT path FROM t_admin_audit", String.class))
                .isEqualTo("/api/v1/languages/" + compiled.getId());
    }

    @Test
    void changesHowItIsCompiledButNeverHowItIsRun() throws Exception {
        update(compiled, false, "  /usr/bin/cc -O2 {src_path} -o {exe_path} ", -1L).andExpect(status().isOk());

        assertThat(languages.findById(compiled.getId()).orElseThrow()).satisfies(l -> {
            assertThat(l.getCompileCommand()).isEqualTo("/usr/bin/cc -O2 {src_path} -o {exe_path}");
            assertThat(l.getCompileMaxMemory()).isEqualTo(-1);
            assertThat(l.getRunCommand()).isEqualTo("{exe_path}");
            assertThat(l.isDisabled()).isFalse();
        });
    }

    @Test
    void refusesACommandOrMemoryThatCouldNotCompileAnything() throws Exception {
        for (String bad : new String[] {null, "", "  ", "/usr/bin/cc", "/usr/bin/cc {src_path}\nrm",
                "{src_path}" + "x".repeat(250)}) {
            update(compiled, false, bad, 128 * MB).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COMPILE_COMMAND_INVALID"));
        }
        for (Long bad : new Long[] {null, -2L, 0L, 16 * MB - 1, 4096 * MB + 1}) {
            update(compiled, false, COMMAND, bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COMPILE_MEMORY_INVALID"));
        }
        update(compiled, null, COMMAND, 128 * MB).andExpect(status().isBadRequest());

        assertThat(languages.findById(compiled.getId()).orElseThrow().getCompileCommand()).isEqualTo(COMMAND);
    }

    @Test
    void aScriptLanguageHasNoCompileCommandButCanBeDisabled() throws Exception {
        update(interpreted, false, COMMAND, 128 * MB).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMPILE_COMMAND_NOT_ALLOWED"));
        update(interpreted, true, null, null).andExpect(status().isOk());

        assertThat(languages.findById(interpreted.getId()).orElseThrow().isDisabled()).isTrue();
    }

    @Test
    void onlyHoldersOfThePermissionMaySeeOrChangeThem() throws Exception {
        mvc.perform(get("/api/v1/languages/all")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/languages/all").with(admin("submission:rejudge"))).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/languages/{id}", compiled.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"disabled\":true}").with(admin("submission:rejudge"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/audit/submission").with(admin("audit:read"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value(403));
        mvc.perform(get("/api/v1/audit/submission").with(admin("submission:rejudge")))
                .andExpect(status().isForbidden());
    }

    @Test
    void anUnknownOrMalformedIdIsAClientError() throws Exception {
        update(Language.builder().id(UUID.randomUUID()).build(), true, null, null).andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/languages/nope").contentType(MediaType.APPLICATION_JSON)
                .content("{\"disabled\":true}").with(admin("language:update"))).andExpect(status().isBadRequest());
    }
}
