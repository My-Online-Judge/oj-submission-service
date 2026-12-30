package vn.thanhtuanle.messaging.event;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * One inline test case of a run, as qduoj's {@code JudgeServer.judge} takes it in {@code test_case}: the input, and
 * the expected {@code output} it compares with, or on a checker problem hands to the checker. For a case the user gave
 * no expected output for it is an empty string without a checker, and left out with one.
 */
public record RunTestCase(String input, @JsonInclude(JsonInclude.Include.NON_NULL) String output) {
}
