package vn.thanhtuanle.language.dto;

import jakarta.validation.constraints.NotNull;

/**
 * What an admin may change of a language. The run command is not here: Java's carries the security policy that keeps a
 * submission off the test data.
 *
 * @param compileCommand   must stay empty for a language without a compile step
 * @param compileMaxMemory bytes, or -1 for no limit; ignored without a compile step
 */
public record UpdateLanguageRequest(@NotNull(message = "disabled is required") Boolean disabled,
                                    String compileCommand, Long compileMaxMemory) {
}
