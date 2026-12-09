package io.maga.hyperos.xposed;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static io.maga.hyperos.notif.NotificationPriorityPolicy.shouldForceAmbient;
import static org.junit.Assert.*;

public class AmbientOverrideSetTest {
    @Test public void delegatesReadsAndWritesWhenOverrideIsFalse() {
        Set<Object> original = new LinkedHashSet<>(List.of("low", "other"));
        ThreadLocal<Boolean> override = new ThreadLocal<>();
        override.set(Boolean.FALSE);
        try {
            AmbientOverrideSet wrapped = new AmbientOverrideSet(original, override);
            assertTrue(AmbientOverrideSet.isWrapped(wrapped));
            assertFalse(AmbientOverrideSet.isWrapped(original));
            assertSame(original, wrapped.unwrap());
            assertEquals(original, wrapped);
            assertEquals(wrapped, original);
            assertEquals(original.hashCode(), wrapped.hashCode());
            assertTrue(wrapped.contains("low"));
            assertFalse(wrapped.contains("missing"));
            assertArrayEquals(new Object[]{"low", "other"}, wrapped.toArray());
            assertArrayEquals(new String[]{"low", "other"}, wrapped.toArray(new String[0]));
            assertArrayEquals(new String[]{"low", "other"}, wrapped.toArray(String[]::new));
            var copied = new ArrayList<>();
            wrapped.forEach(copied::add);
            assertEquals(List.of("low", "other"), copied);
            assertTrue(wrapped.add("new"));
            assertTrue(wrapped.removeIf("low"::equals));
            assertEquals(List.of("other", "new"), wrapped.stream().toList());
            assertEquals(Set.of("other", "new"), original);
            wrapped.clear();
            assertTrue(original.isEmpty());
            assertTrue(wrapped.isEmpty());
        } finally {
            override.remove();
        }
    }

    @Test public void overrideAffectsOnlyContainsAndOnlyOnTheCallingThread() throws Exception {
        ThreadLocal<Boolean> override = new ThreadLocal<>();
        AmbientOverrideSet wrapped = new AmbientOverrideSet(Set.of(), override);
        override.set(Boolean.TRUE);
        try {
            assertTrue(wrapped.contains("absent"));
            assertTrue(wrapped.contains(null));
            assertTrue(wrapped.isEmpty());
            assertEquals(0, wrapped.size());
            assertFalse(wrapped.iterator().hasNext());
            assertEquals(0, wrapped.toArray().length);
            assertFalse(wrapped.containsAll(List.of("absent")));
            FutureTask<Boolean> otherThread = new FutureTask<>(() -> wrapped.contains("absent"));
            new Thread(otherThread, "ambient-test").start();
            assertFalse(otherThread.get(5, TimeUnit.SECONDS));
        } finally {
            override.remove();
        }
        assertFalse(wrapped.contains("absent"));
    }

    @Test public void channelTransitionsRecomputeAmbientAndRestoreNestedState() {
        ThreadLocal<Boolean> override = new ThreadLocal<>();
        AmbientOverrideSet wrapped = new AmbientOverrideSet(Set.of("stock-low"), override);
        assertFalse(probe(wrapped, override, true, 3));
        assertTrue(probe(wrapped, override, true, 1)); // 3 -> 1
        assertNull(override.get());
        assertFalse(wrapped.contains("alerting"));
        assertFalse(probe(wrapped, override, true, 3)); // 1 -> 3
        assertTrue(probe(wrapped, override, true, 1));
        assertFalse(probe(wrapped, override, false, 1));
        override.set(Boolean.TRUE);
        try {
            assertFalse(probe(wrapped, override, true, 3));
            assertSame(Boolean.TRUE, override.get());
            assertTrue(wrapped.contains("alerting"));
        } finally {
            override.remove();
        }
        assertFalse(wrapped.contains("alerting"));
        assertTrue(wrapped.contains("stock-low"));
    }

    private static boolean probe(Collection<?> wrapped, ThreadLocal<Boolean> override,
            boolean enabled, int importance) {
        Boolean previous = override.get();
        override.set(shouldForceAmbient(enabled, importance, false));
        try {
            return wrapped.contains("alerting");
        } finally {
            if (previous == null) override.remove();
            else override.set(previous);
        }
    }
}
