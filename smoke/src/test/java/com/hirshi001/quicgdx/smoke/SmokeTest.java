package com.hirshi001.quicgdx.smoke;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The program that other platforms are tried with has to work here first. */
@Timeout(120)
class SmokeTest {
	@Test
	void everyStepPassesOnThisMachine () throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		boolean ok = Smoke.run(new PrintStream(bytes, true, "UTF-8"));
		String report = bytes.toString("UTF-8");
		System.out.print(report);
		assertTrue(ok, report);
		assertTrue(report.contains("DONE 9 passed, 0 failed"), report);
	}
}
