package io.maga.hyperos.core;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.maga.hyperos.core.ConfigModel.Mode;

public class RuntimeStateTest {
    @Test public void heartbeatExpiresAndNeverMatchesAnotherPackage() {
        long now = 50_000;
        RuntimeState r = new RuntimeState("example.active", Mode.HIDE_BAR, "测试", true,
                34, 0x200, false, true, 0, false, true, "revision").heartbeat(now);
        assertTrue(r.matches("example.active", now + RuntimeState.MAX_AGE_MS));
        assertFalse(r.matches("example.other", now));
        assertFalse(r.activeNow(now - 1));
        assertFalse(r.activeNow(now + RuntimeState.MAX_AGE_MS + 1));
        assertFalse(RuntimeState.empty().activeNow(now));
    }
    @Test public void runtimeJsonRoundTripPreservesDecisionAndSafetyGuards() {
        RuntimeState original = new RuntimeState("example.ime", Mode.NORMAL, "输入法可见", false,
                35, 0, true, true, 1234, true, true, "config", 42);
        RuntimeState copy = RuntimeState.fromJson(original.toJson());
        assertTrue(original.sameDecision(copy));
        assertTrue(copy.imeVisible);
        assertTrue(copy.navHiddenByApp);
        assertTrue(copy.systemServerHookActive);
        assertEquals(1234, copy.updatedAt);
        assertEquals(42, copy.bootCount);
        assertFalse(RuntimeState.fromJson("broken json").systemServerHookActive);
    }
    @Test public void bootCountSessionStaysActiveWithoutHeartbeatsAndInvalidatesAfterReboot() {
        long t0 = 10_000L;
        long hoursLater = t0 + 6 * 3_600_000L;
        RuntimeState session = new RuntimeState("example.active", Mode.HIDE_BAR, "测试", true,
                34, 0x200, false, true, 0, false, true, "rev").heartbeat(t0, 15);
        assertEquals(15, session.bootCount);
        assertTrue(session.activeNow(hoursLater, 15));
        assertTrue(session.matches("example.active", hoursLater, 15));
        assertFalse(session.matches("example.other", hoursLater, 15));
        // Reboot increments BOOT_COUNT: stale state becomes inactive immediately even within MAX_AGE_MS.
        assertFalse(session.activeNow(t0 + 1_000L, 16));
        assertFalse(session.matches("example.active", t0 + 1_000L, 16));
        // Inactive hook never counts as active even if bootCount matches.
        RuntimeState inactive = new RuntimeState("example.active", Mode.HIDE_BAR, "测试", true,
                34, 0x200, false, false, t0, false, true, "rev", 15);
        assertFalse(inactive.activeNow(t0, 15));
        assertFalse(RuntimeState.empty().activeNow(hoursLater, 15));
    }
    @Test public void bootCountFallsBackToLegacyWindowWhenUnavailable() {
        long now = 50_000L;
        // Legacy JSON without bootCount field deserializes with bootCount == 0.
        RuntimeState legacy = RuntimeState.fromJson(
                "{\"foregroundPkg\":\"example.legacy\",\"effectiveMode\":\"HIDE_BAR\",\"reason\":\"legacy\","
                        + "\"systemServerHookActive\":true,\"updatedAt\":" + now + ",\"eligible\":true,\"configRevision\":\"r1\"}");
        assertEquals(0, legacy.bootCount);
        assertTrue(legacy.activeNow(now + RuntimeState.MAX_AGE_MS, 20));
        assertTrue(legacy.matches("example.legacy", now + RuntimeState.MAX_AGE_MS, 20));
        assertFalse(legacy.activeNow(now + RuntimeState.MAX_AGE_MS + 1, 20));
        // State with bootCount falls back to MAX_AGE_MS if currentBootCount is unavailable (0).
        RuntimeState withBoot = new RuntimeState("example.boot", Mode.HIDE_BAR, "测试", true,
                34, 0, false, true, 0, false, true, "r1").heartbeat(now, 20);
        assertTrue(withBoot.activeNow(now + RuntimeState.MAX_AGE_MS, 0));
        assertFalse(withBoot.activeNow(now + RuntimeState.MAX_AGE_MS + 1, 0));
        // sameDecision distinguishes bootCount changes.
        assertFalse(withBoot.sameDecision(withBoot.heartbeat(now, 21)));
    }
}
