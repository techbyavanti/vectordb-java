package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** Runs every {@link CoreChecks} check as its own JUnit test. */
class CoreChecksTest {

  @TestFactory
  Stream<DynamicTest> coreChecks() {
    return CoreChecks.all().entrySet().stream()
        .map(e ->
            DynamicTest.dynamicTest(
                e.getKey(),
                () -> {
                  List<String> failed = CoreChecks.runOne(e.getValue());
                  assertEquals(List.of(), failed, "failed assertions in " + e.getKey());
                }));
  }
}
