package vn.thanhtuanle.language;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.entity.Language;
import vn.thanhtuanle.language.dto.LanguageResponseDto;
import vn.thanhtuanle.language.dto.UpdateLanguageRequest;
import vn.thanhtuanle.language.mapper.LanguageMapper;
import vn.thanhtuanle.oj.common.web.error.AppException;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class LanguageService {

    private static final int COMMAND_MAX = 255;
    private static final long NO_LIMIT = -1;
    private static final long COMPILE_MEMORY_MIN = 16L * 1024 * 1024;
    private static final long COMPILE_MEMORY_MAX = 4L * 1024 * 1024 * 1024;

    private final LanguageRepository languageRepository;
    private final LanguageMapper languageMapper;

    @Transactional(readOnly = true)
    public List<LanguageResponseDto> getAllLanguages() {
        log.info("Fetching all active programming languages");

        return languageRepository.findAllByIsDisabledFalseOrderByNameAsc()
                .stream()
                .map(languageMapper::toResponseDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LanguageResponseDto> getEveryLanguage() {
        return languageRepository.findAll(Sort.by("name")).stream().map(languageMapper::toResponseDto).toList();
    }

    /**
     * New submissions and runs see the change at once; a submission already queued keeps the command it was queued with,
     * and a rejudge uses the new one. A disabled language takes no new submission, but its old ones can be rejudged, and
     * a disabled C++ still compiles the checkers ({@code CheckerLanguages}).
     */
    @Transactional
    public LanguageResponseDto update(UUID id, UpdateLanguageRequest request) {
        Language language = languageRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.LANGUAGE_NOT_FOUND));
        String command = request.compileCommand() == null ? "" : request.compileCommand().trim();
        if (language.getCompileCommand() == null || language.getCompileCommand().isBlank()) {
            if (!command.isEmpty()) {
                throw new AppException(ErrorCode.COMPILE_COMMAND_NOT_ALLOWED);
            }
        } else {
            if (command.length() > COMMAND_MAX || !command.contains("{src_path}")
                    || command.chars().anyMatch(Character::isISOControl)) {
                throw new AppException(ErrorCode.COMPILE_COMMAND_INVALID);
            }
            Long memory = request.compileMaxMemory();
            if (memory == null || memory != NO_LIMIT && (memory < COMPILE_MEMORY_MIN || memory > COMPILE_MEMORY_MAX)) {
                throw new AppException(ErrorCode.COMPILE_MEMORY_INVALID);
            }
            language.setCompileCommand(command);
            language.setCompileMaxMemory(memory);
        }
        language.setDisabled(request.disabled());
        log.info("Updated language {}: disabled={}", language.getIdentifier(), request.disabled());
        return languageMapper.toResponseDto(languageRepository.saveAndFlush(language));
    }

}
