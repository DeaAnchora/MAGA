package io.maga.hyperos.home;

import static io.maga.hyperos.home.HomeConfigProtocol.*;
import static org.junit.Assert.*;
import org.junit.Test;
import io.maga.hyperos.core.ConfigModel;
import io.maga.hyperos.core.ConfigBackup;

public class HomeConfigProtocolTest {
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
}
