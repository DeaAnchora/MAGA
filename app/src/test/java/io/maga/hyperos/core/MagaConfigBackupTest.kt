package io.maga.hyperos.core

import io.maga.hyperos.pageblur.Config
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MagaConfigBackupTest {
    private val bar=ConfigModel.defaults()
    private val page=Config(maxRadius=34,darkening=60,pageBlurStates="101",keepSpan=false)
    private val n=MagaConfigBackup.Notifications(false,true,setOf("org.b","org.a"))
    private fun file()=MagaConfigBackup.encode(bar,page,n,"1.0.0",123L)
    private fun reject(change:(JSONObject)->Unit){val obj=JSONObject(file());change(obj);assertThrows(IllegalArgumentException::class.java){MagaConfigBackup.parse(obj.toString())}}
    @Test fun allSectionsRoundTrip(){val parsed=MagaConfigBackup.parse("\uFEFF"+file());assertEquals(page,parsed.page);assertEquals(n,parsed.notifications);assertEquals(bar.toJson(),parsed.config().toJson());assertEquals(123L,parsed.exportedAt())}
    @Test fun acceptsLegacyWrapped(){val parsed=MagaConfigBackup.parse(ConfigBackup.export(bar,"1.1.3",123));assertNull(parsed.page);assertNull(parsed.notifications);assertTrue(parsed.wrappedFormat())}
    @Test fun acceptsLegacyBare(){assertFalse(MagaConfigBackup.parse(bar.toJson()).wrappedFormat())}
    @Test fun mergeKeepsLocalSwitchesAndCombinesPackages(){val local=MagaConfigBackup.Notifications(true,false,setOf("org.c"));assertEquals(local.copy(pins=setOf("org.c","org.a","org.b")),n.merge(local))}
    @Test fun rejectsFutureVersions(){reject{it.put("version",2)}}
    @Test fun requiresAllThreeSections(){for(k in listOf("pageBlur","hyperBar","notifPriority"))reject{it.remove(k)}}
    @Test fun rejectsClampedOrDefaultedPageValues(){reject{it.getJSONObject("pageBlur").put("maxRadius",120)};reject{it.getJSONObject("pageBlur").remove("enabled")}}
    @Test fun rejectsCoercedSwitchAndIllegalPins(){reject{it.getJSONObject("notifPriority").put("pinEnabled","false")};reject{it.getJSONObject("notifPriority").getJSONArray("pins").put("bad name")}}
    @Test fun rejectsTrailingDataAndOversize(){for(text in listOf(file()+" !","x".repeat(ConfigBackup.MAX_BACKUP_BYTES+1)))assertThrows(IllegalArgumentException::class.java){MagaConfigBackup.parse(text)}}
}
