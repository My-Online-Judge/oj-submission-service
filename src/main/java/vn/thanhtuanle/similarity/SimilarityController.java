package vn.thanhtuanle.similarity;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.thanhtuanle.common.constant.Routes;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;

import java.util.UUID;

@RestController
@RequestMapping(Routes.SUBMISSIONS + "/similarity")
@RequiredArgsConstructor
public class SimilarityController {

    private final SimilarityService similarity;

    @GetMapping
    @PreAuthorize("hasAuthority('submission:read_any')")
    @Operation(summary = "The most alike accepted solutions of a contest's problem (admin only)")
    public ApiResponse<SimilarityReport> compare(@RequestParam UUID contestId, @RequestParam String problemSlug) {
        return ApiResponse.success(similarity.compare(contestId, problemSlug));
    }
}
