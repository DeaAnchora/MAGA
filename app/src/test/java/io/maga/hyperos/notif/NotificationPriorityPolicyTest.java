package io.maga.hyperos.notif;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.maga.hyperos.notif.NotificationPriorityPolicy.*;

public class NotificationPriorityPolicyTest {
    @Test public void ambientDecisionMatrix() {
        int[] levels = {4, 3, 2, 1, 0, -1000};
        boolean[] expectedWithoutRanking = {false, false, false, true, false, false};
        boolean[] expectedWithRanking = {true, true, true, true, false, false};
        for (int i = 0; i < levels.length; i++) {
            int level = levels[i];
            assertFalse("disabled, level " + level, shouldForceAmbient(false, level, false));
            assertFalse("disabled, ambient ranking, level " + level, shouldForceAmbient(false, level, true));
            assertEquals("level " + level, expectedWithoutRanking[i], shouldForceAmbient(true, level, false));
            assertEquals("ambient ranking, level " + level, expectedWithRanking[i],
                    shouldForceAmbient(true, level, true));
        }
    }

    @Test public void pinsUseSectionIdentity() {
        Object section = new String("section");
        assertEquals(0, orderPinned(section, new String("section"), true, false));
        assertEquals(0, orderPinned(null, section, true, false));
        assertEquals(0, orderPinned(null, null, true, false));
        assertEquals(-1, orderPinned(section, section, true, false));
        assertEquals(1, orderPinned(section, section, false, true));
        assertEquals(0, orderPinned(section, section, true, true));
        assertEquals(0, orderPinned(section, section, false, false));
    }

    private record Row(String name, Object section, int sectionIndex, boolean pinned, int originalRank) {}

    @Test public void pinnedRowsSortWithinMixedSectionsWithOriginalTies() {
        Object first = new Object(), second = new Object();
        // Model the flags produced by the SystemUI index. Neither ALL, bundles nor
        // secondary-user rows qualify to be pinned, even in a section with pins.
        Row all = new Row("UserHandle.ALL", first, 0, false, 0);
        Row bundle = new Row("BundleEntry", first, 0, false, 1);
        Row pin1 = new Row("main pin 1", first, 0, true, 2);
        Row secondary = new Row("secondary user", first, 0, false, 3);
        Row pin2 = new Row("main pin 2", first, 0, true, 4);
        Row tie = new Row("same original rank", first, 0, true, 4);
        Row unpinned = new Row("main unpinned", second, 1, false, 0);
        Row otherPin = new Row("other section pin", second, 1, true, 1);
        List<Row> input = List.of(unpinned, all, bundle, tie, pin1, secondary, pin2, otherPin);
        Comparator<Row> original = Comparator.comparingInt(Row::sectionIndex)
                .thenComparingInt(Row::originalRank);
        Comparator<Row> comparator = (a, b) -> {
            int order = orderPinned(a.section(), b.section(), a.pinned(), b.pinned());
            return order != 0 ? order : original.compare(a, b);
        };
        for (Row a : input) for (Row b : input) for (Row c : input) {
            int ab = comparator.compare(a, b), bc = comparator.compare(b, c), ac = comparator.compare(a, c);
            assertEquals(Integer.signum(ab), -Integer.signum(comparator.compare(b, a)));
            if (ab <= 0 && bc <= 0) assertTrue(ac <= 0);
            if (ab == 0) assertEquals(Integer.signum(ac), Integer.signum(bc));
        }
        assertEquals(List.of(pin1, tie, pin2, all, bundle, secondary, otherPin, unpinned),
                input.stream().sorted(comparator).toList());
    }

    @Test public void defaultsAndCorruptSwitch(){assertTrue(enabled(null));assertTrue(enabled("1"));assertFalse(enabled("0"));assertFalse(enabled("true"));}
    @Test public void onlyFourChoices(){for(int i=1;i<=4;i++)assertEquals(i,choice(""+i));for(Object bad:new Object[]{null,"0",1," 4","+2","5","-1000"})assertEquals(-1,choice(bad));}
    @Test public void cannotUnblockOrInventImportance(){for(int imp:new int[]{-1000,0,5})assertFalse(editable(imp,true,true,false));}
    @Test public void allGuardsRequired(){for(int imp=1;imp<=4;imp++){assertTrue(editable(imp,true,true,false));assertFalse(editable(imp,false,true,false));assertFalse(editable(imp,true,false,false));assertFalse(editable(imp,true,true,true));}}
    @Test public void sectionMustBeSameInstance(){Set<String> p=Set.of("a");assertEquals(0,order(new String("s"),new String("s"),"a","b",p));assertEquals(0,order(null,null,"a","b",p));}
    @Test public void unknownRepresentativesAndDisabledDelegate(){Object s=new Object();assertEquals(0,order(s,s,"a",null,Set.of("a")));assertEquals(0,order(s,s,"a","b",Set.of()));}
    @Test public void strictWeakOrderWithOriginalTiebreaker(){Object s=new Object();Set<String> pins=Set.of("b","d");List<String> items=List.of("a","b","c","d");Comparator<String> cmp=(a,b)->{int n=order(s,s,a,b,pins);return n==0?a.compareTo(b):n;};for(String a:items)for(String b:items)for(String c:items){assertEquals(Integer.signum(cmp.compare(a,b)),-Integer.signum(cmp.compare(b,a)));if(cmp.compare(a,b)<=0&&cmp.compare(b,c)<=0)assertTrue(cmp.compare(a,c)<=0);}assertEquals(List.of("b","d","a","c"),items.stream().sorted(cmp).toList());}
}
