package com.neurofusion.ai
import org.junit.Test
import org.junit.Assert.*
class DeviceComparisonPlanTest {
    @Test fun sequenceAndBound(){
        assertEquals(listOf("cpu","gpu"),DeviceComparisonPlan.routes)
        assertEquals(128,DeviceComparisonPlan.MAX_OUTPUT)
    }
    @Test fun stopOnThermalOrCancel(){
        assertTrue(DeviceComparisonPlan.canContinue(false,false,2))
        assertFalse(DeviceComparisonPlan.canContinue(true,false,0))
        assertFalse(DeviceComparisonPlan.canContinue(false,true,0))
        assertFalse(DeviceComparisonPlan.canContinue(false,false,3))
    }
}
