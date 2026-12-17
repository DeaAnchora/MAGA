package io.maga.hyperos.home;

import static io.maga.hyperos.home.HomeConfigProtocol.*;
import static org.junit.Assert.*;
import org.junit.Test;
import io.maga.hyperos.core.ConfigModel;
import io.maga.hyperos.core.ConfigBackup;

public class HomeConfigProtocolTest {
    @Test public void effectiveSnapshotOnlyChangesOnPublishedFields() {
        assertEquals(2, VERSION);
        assertEquals(64, REPLY_BYTES);
        var m = ConfigModel.defaults();
        var first = Snapshot.update(null, m);
        assertSame(first, Snapshot.update(first, m.controls(false,false,m.fallbackModeWithoutA11y,false)));
        assertSame(first, Snapshot.update(first, m.tabletHome(false,false,false,false,30,true)));
        var next = Snapshot.update(first, m.tabletHome(true,false,false,true,36,true));
        assertEquals(2, next.revision());
        assertEquals(36, next.cornerRadiusDp());
        assertTrue(next.iconGlassBorder());
        assertFalse(new Snapshot(1,false,1,true,10,true).iconGlassBorder());
        assertFalse(new Snapshot(1,true,0,true,10,true).iconGlassBorder());
        for (int r : new int[]{-1,9,37}) {
            try { new Snapshot(1,true,1,false,r,true); fail(); }
            catch (IllegalArgumentException expected) { /* invalid radius */ }
        }
    }
    @Test public void tabletStyleBackupAndClamp() {
        var old = ConfigModel.fromJson("{}");
        assertFalse(old.tabletHomeUnifiedCornerEnabled || old.tabletHomeIconGlassBorder);
        assertEquals(24, old.tabletHomeCornerRadiusDp);
        assertEquals(10, old.tabletHome(false,false,false,true,1,false).tabletHomeCornerRadiusDp);
        var m = old.tabletHome(true,false,true,true,50,true).controls(false,false,old.fallbackModeWithoutA11y,false);
        var loaded = ConfigBackup.parse(ConfigBackup.export(m,"test",123)).config();
        assertTrue(loaded.tabletHomeUnifiedCornerEnabled && loaded.tabletHomeIconGlassBorder);
        assertEquals(36, loaded.tabletHomeCornerRadiusDp);
    }
    @Test public void endpointChecksBothIdentities() {
        String[] home = {HOME}, app = {APP};
        assertTrue(allowed(QUERY,10001,25,home,HOME));
        assertTrue(allowed(REPORT,10001,25,home,HOME));
        assertTrue(allowed(QUERY,10002,25,app,APP));
        assertFalse(allowed(REPORT,10002,25,app,APP));
        assertFalse(allowed(QUERY,10002,25,app,HOME));
        assertFalse(allowed(QUERY,10001,25,home,HOME+":safe_mode"));
        assertFalse(allowed(QUERY,10001,25,new String[]{HOME,APP},HOME));
        assertFalse(allowed(QUERY,10001,0,home,HOME));
        assertFalse(allowed(QUERY,1000,25,home,HOME));
        assertFalse(allowed(1,10001,25,home,HOME));
    }
    @Test public void statusIsLeasedAndConsistent() {
        Beat b = new Beat(100,10000,7,0,2);
        assertTrue(b.valid()); assertTrue(b.online(5099));
        assertFalse(b.online(5100)); assertFalse(b.online(99));
        assertFalse(new Beat(100,10000,4,0,0).valid());
        assertFalse(new Beat(100,10000,7,1,0).valid());
        assertEquals(new Snapshot(1,false,ICON_OFF,false),new Snapshot(1,false,true,true,true));
    }
    @Test public void iconModeUsesThreeValuesInOriginalField() {
        assertEquals(0,new Snapshot(1,true,false,true,true).iconMode());
        assertEquals(1,new Snapshot(1,true,true,false,true).iconMode());
        assertEquals(2,new Snapshot(1,true,true,true,true).iconMode());
        assertFalse(validIconMode(-1));
        assertFalse(validIconMode(3));
    }
    @Test public void existingControlsPreserveHomeAndBackup() {
        var old = ConfigModel.fromJson("{}");
        assertFalse(old.tabletHomeBigSingleIcon || old.tabletHomeFolderFreeResize || old.tabletHomeHideBigIconTitle);
        var m = old.tabletHome(true,false,true).controls(false,false,old.fallbackModeWithoutA11y,false);
        var loaded = ConfigBackup.parse(ConfigBackup.export(m,"test",123)).config();
        assertTrue(loaded.tabletHomeBigSingleIcon);
        assertTrue(loaded.tabletHomeHideBigIconTitle);
        assertFalse(loaded.tabletHomeFolderFreeResize || loaded.enabled);
    }
    @Test public void glassRoundTripAndRevision() {
        var base = ConfigModel.fromJson("{}");
        assertEquals(1, base.tabletHomeIconGlassStyle);
        Snapshot previous = Snapshot.update(null, base);
        assertEquals(0, previous.glass());
        for (int style = 1; style <= 3; style++) {
            var m = base.tabletHome(true,false,false,false,24,true,style);
            var copy = ConfigModel.fromJson(m.toJson());
            assertEquals(m, copy);
            assertEquals(m.hashCode(), copy.hashCode());
            assertEquals(style, ConfigBackup.parse(ConfigBackup.export(m,"test",123)).config().tabletHomeIconGlassStyle);
            var next = Snapshot.update(previous, m);
            assertEquals(style, next.glass());
            assertEquals(previous.revision()+1, next.revision());
            assertSame(next, Snapshot.update(next, copy));
            assertEquals(0, Snapshot.update(next, m.tabletHome(false,false,false)).glass());
            assertEquals(0, Snapshot.update(next, m.tabletHome(true,false,false,false,24,false)).glass());
            previous = next;
        }
        for (int bad : new int[]{-1,4}) {
            assertEquals(1, base.tabletHome(true,false,false,false,24,true,bad).tabletHomeIconGlassStyle);
            try { new Snapshot(1,true,1,false,0,bad); fail(); }
            catch (IllegalArgumentException expected) { /* invalid wire value */ }
        }
    }
}
