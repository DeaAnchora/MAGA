package io.maga.hyperos.notif;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.maga.hyperos.notif.NotifPriorityStore.*;

public class NotifPriorityStoreTest {
    @Test public void missingAndEmptyAreEmpty(){assertEquals(Set.of(),parse(null));assertEquals(Set.of(),parse(" [ \n ] "));}
    @Test public void duplicatesDeduplicate(){assertEquals(Set.of("org.a"),parse("[\"org.a\", \"org.a\"]"));}
    @Test public void deterministicEncoding(){assertEquals("[\"a.c\",\"org.a\"]",encode(List.of("org.a","a.c","a.c")));}
    @Test public void acceptsPlatformAndMixedCase(){assertTrue(valid("android"));assertTrue(valid("com.Example9.foo_bar"));}
    @Test public void rejectsInvalidIds(){for(String id:new String[]{null,"","single","1a.org","a..b","a.3b",".app","pkg.a$","a.b\n","bad/name","a."+"b".repeat(254)})assertFalse(id,valid(id));}
    @Test public void malformedInputNeverBecomesEmpty(){for(String s:new String[]{"", "{}","[false]","[\"a.b\",]","['a.b']","[\"bad\"]", "[\"a.b\"]!"})assertThrows(IllegalArgumentException.class,()->parse(s));}
    @Test public void refusesOversizeInput(){assertThrows(IllegalArgumentException.class,()->parse("["+" ".repeat(100000)+"]"));}
    @Test public void refusesInvalidEdits(){assertThrows(IllegalArgumentException.class,()->change(Set.of(),"bad",true));assertThrows(IllegalArgumentException.class,()->encode(List.of("bad")));}
    @Test public void updatesAreIdempotentAndImmutable(){Set<String> s=parse("[]"),n=change(s,"a.b",true);assertTrue(s.isEmpty());assertEquals(n,change(n,"a.b",true));assertEquals(s,change(n,"a.b",false));assertEquals(n,parse(encode(n)));assertThrows(UnsupportedOperationException.class,()->n.add("c.d"));}
}
