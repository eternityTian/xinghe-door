package com.ettiancoder.xinghe;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.ettiancoder.xinghe.DoorPermit.*;
import static com.ettiancoder.xinghe.DoorRecovery.*;

public class DoorRecoveryTest {
    private final String pair = "ab".repeat(16);

    @Test public void onlyAfterBootAndExplicitActivation() {
        assertTrue(bootAllowed(true,3,4,120,100,"test",pair,false));
        assertFalse(bootAllowed(false,3,4,120,100,"test",pair,false));
        assertFalse(bootAllowed(true,3,3,120,100,"test",pair,false));
        assertFalse(bootAllowed(true,-1,3,120,100,"test",pair,false));
        assertFalse(bootAllowed(true,3,4,0,0,"test",pair,false));
    }
    @Test public void refusesUserStopAndPendingOrMissingState() {
        assertFalse(bootAllowed(true,2,3,120,120,"test",pair,false));
        assertFalse(bootAllowed(true,2,3,120,131,"test",pair,false));
        assertFalse(bootAllowed(true,2,3,120,0,"test",pair,true));
        assertFalse(bootAllowed(true,2,3,120,0,null,pair,false));
        assertFalse(bootAllowed(true,2,3,120,0,"test","",false));
    }
    @Test public void cannotSubstituteKeys() {
        assertFalse(sameGrant("one","two",true));
        assertFalse(sameGrant("one","one",false));
        assertFalse(sameGrant(null,null,true));
        assertTrue(sameGrant("one","one",true));
    }
    @Test public void refreshContinuesWaitingButNeverResends() {
        DoorPermit p = new DoorPermit(VOICE,"one",100,300);
        assertFalse(p.renewed("two",200,1000));
        assertTrue(p.renewed("one",200,1000));
        assertTrue(p.commit(1,VOICE,p.tag,800,801));
        assertFalse(p.renewed("one",802,2000));
        assertTrue(p.spend(1,"one",803));
        assertFalse(p.renewed("one",810,2000));
        assertFalse(p.spend(1,"one",820));
    }
    @Test public void shrinkPeriodOrExpireWithoutRearming() {
        DoorPermit p = new DoorPermit(VOICE,"one",100,3000);
        assertTrue(p.renewed("one",200,10));
        assertFalse(p.waiting(210));
        assertFalse(p.renewed("one",211,3000));
        assertFalse(new DoorPermit(TEST,"",100,300).renewed("",110,2000));
        assertEquals(0,left(30,30));
        assertEquals(0,left(50,30));
        assertEquals(30,left(50,80));
        assertEquals(MAX_DURATION,left(1,Long.MAX_VALUE));
    }
}
