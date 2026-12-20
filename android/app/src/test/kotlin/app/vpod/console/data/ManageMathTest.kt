package app.vpod.console.data

import app.vpod.console.core.SnapshotNodeDto
import app.vpod.console.core.VmManageConfigDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этапы 9–14: чистые функции управляющих операций (JVM-тесты). */
class ManageMathTest {

    @Test
    fun flattenSnapshots_depthFirstWithDepth() {
        val tree = listOf(
            SnapshotNodeDto(
                id = "a",
                name = "root",
                children = listOf(
                    SnapshotNodeDto(
                        id = "a1",
                        name = "child",
                        children = listOf(SnapshotNodeDto(id = "a1x", name = "grand")),
                    ),
                    SnapshotNodeDto(id = "a2", name = "child2"),
                ),
            ),
            SnapshotNodeDto(id = "b", name = "root2"),
        )
        val flat = ManageMath.flattenSnapshots(tree)
        assertEquals(listOf("a", "a1", "a1x", "a2", "b"), flat.map { it.id })
        assertEquals(listOf(0, 1, 2, 1, 0), flat.map { it.depth })
        assertTrue(ManageMath.flattenSnapshots(emptyList()).isEmpty())
    }

    @Test
    fun validateVmConfig_boundsAndAlignment() {
        assertNull(ManageMath.validateVmConfig(null, null))
        assertNull(ManageMath.validateVmConfig(1, 4L))
        assertNull(ManageMath.validateVmConfig(1024, 4194304L))
        assertNull(ManageMath.validateVmConfig(4, 8192L))

        assertNotNull(ManageMath.validateVmConfig(0, null))
        assertNotNull(ManageMath.validateVmConfig(1025, null))
        assertNotNull(ManageMath.validateVmConfig(null, 0L))
        assertNotNull(ManageMath.validateVmConfig(null, 2L))
        assertNotNull(ManageMath.validateVmConfig(null, 4194308L))
        assertNotNull(ManageMath.validateVmConfig(null, 8193L))
    }

    @Test
    fun validateDisk_bounds() {
        assertNull(ManageMath.validateDisk(1))
        assertNull(ManageMath.validateDisk(60000))
        assertNotNull(ManageMath.validateDisk(0))
        assertNotNull(ManageMath.validateDisk(60001))
    }

    @Test
    fun validateDnsServers_parsesAndFilters() {
        val out = ManageMath.validateDnsServers("8.8.8.8, 1.1.1.1; 2001:db8::1  bad-host 999.1.1.1")
        assertEquals(listOf("8.8.8.8", "1.1.1.1", "2001:db8::1"), out)
        assertTrue(ManageMath.validateDnsServers("  , ; ").isEmpty())
    }

    @Test
    fun validateNtpServers_acceptsIpAndHostname() {
        val out = ManageMath.validateNtpServers("pool.ntp.org,10.0.0.1;ntp-1.example.com 2001:db8::1 -bad")
        assertEquals(listOf("pool.ntp.org", "10.0.0.1", "ntp-1.example.com", "2001:db8::1"), out)
    }

    @Test
    fun parseServerList_splitsOnCommaSpaceSemicolon() {
        assertEquals(listOf("a", "b", "c"), ManageMath.parseServerList(" a,b;c  "))
    }

    @Test
    fun redactParams_masksSecrets() {
        val json = ManageMath.redactParams(
            "host.account.add",
            mapOf(
                "hostId" to "h1",
                "id" to "vpod",
                "password" to "s3cr3t",
                "Secret" to "top",
                "passwd" to "p",
            ),
        )
        assertFalse(json.contains("s3cr3t"))
        assertFalse(json.contains("top"))
        assertTrue(json.contains("\"password\":\"***\""))
        assertTrue(json.contains("\"hostId\":\"h1\""))
    }

    @Test
    fun destructiveActions() {
        assertTrue(ManageMath.isDestructivePowerAction("powerOff"))
        assertTrue(ManageMath.isDestructivePowerAction("reset"))
        assertTrue(ManageMath.isDestructivePowerAction("vm.powerOff"))
        assertFalse(ManageMath.isDestructivePowerAction("powerOn"))
        assertFalse(ManageMath.isDestructivePowerAction("suspend"))

        assertTrue(ManageMath.isSnapshotDestructive("revert"))
        assertTrue(ManageMath.isSnapshotDestructive("remove"))
        assertTrue(ManageMath.isSnapshotDestructive("removeAll"))
        assertTrue(ManageMath.isSnapshotDestructive("snapshot.revert"))
        assertFalse(ManageMath.isSnapshotDestructive("create"))
        assertFalse(ManageMath.isSnapshotDestructive("list"))
    }

    @Test
    fun configSummary_formatsCpuAndMemory() {
        val cfg = VmManageConfigDto(numCpus = 4, memoryMB = 8192)
        assertEquals("4 vCPU · 8192 MB", ManageMath.configSummary(cfg))
    }
}
