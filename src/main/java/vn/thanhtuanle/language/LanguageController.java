package vn.thanhtuanle.language;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

import vn.thanhtuanle.common.constant.Routes;
import vn.thanhtuanle.language.dto.LanguageResponseDto;
import vn.thanhtuanle.language.dto.UpdateLanguageRequest;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping(Routes.LANGUAGES)
@RequiredArgsConstructor
@Slf4j
public class LanguageController {

    private final LanguageService languageService;

    @GetMapping
    @Operation(summary = "Get list of languages")
    public ApiResponse<List<LanguageResponseDto>> getLanguages() {
        log.info("Fetch all programming languages");
        return ApiResponse.success(languageService.getAllLanguages());
    }

    @GetMapping("/all")
    @PreAuthorize("hasAuthority('language:update')")
    @Operation(summary = "Every language, disabled ones included (admin only)")
    public ApiResponse<List<LanguageResponseDto>> getEveryLanguage() {
        return ApiResponse.success(languageService.getEveryLanguage());
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('language:update')")
    @Operation(summary = "Enable or disable a language, or change how it is compiled (admin only)")
    public ApiResponse<LanguageResponseDto> update(@PathVariable UUID id,
                                                   @Valid @RequestBody UpdateLanguageRequest request) {
        return ApiResponse.success(languageService.update(id, request));
    }
}
