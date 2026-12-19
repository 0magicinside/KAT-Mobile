package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * The companion-update verifier, against the real FAPs committed under `companion/`.
 * Proves the SHA-256 and the ELF/.fapmeta parser accept the shipped artifacts and reject
 * a wrong checksum or a file that is not a KAT Pocket Remote FAP. Pure functions only;
 * the network fetch and the on-Flipper install are not exercised here.
 */
class CompanionPackageTest {
    private val companion: File = run {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "companion/SHA256SUMS").isFile) dir = dir.parentFile
        File(requireNotNull(dir) { "companion/ not found from ${System.getProperty("user.dir")}" }, "companion")
    }
    private val checksums = File(companion, "SHA256SUMS").readText()
    private fun fap(fw: CompanionFirmware) = File(companion, fw.assetPath).readBytes()

    @Test fun eachShippedFapMatchesItsChecksumAndIsKatPocketRemote() {
        for (fw in CompanionFirmware.values()) {
            val digest = CompanionPackage.expectedDigest(checksums, fw)
            assertTrue("$fw digest is 64 hex", Regex("[0-9a-f]{64}").matches(digest))
            // verify() throws unless the SHA-256, the ARM ELF header and the .fapmeta all check out.
            val manifest = CompanionPackage.verify(fap(fw), digest)
            assertEquals("$fw targets Flipper Zero", 7, manifest.target)
            assertNotEquals(0, manifest.version)
            assertNotEquals(0, manifest.api)
            assertTrue("$fw version label", Regex("""\d+\.\d+""").matches(manifest.versionLabel))
            // manifest() alone agrees with what verify() returned.
            assertEquals(manifest, CompanionPackage.manifest(fap(fw)))
        }
    }

    @Test fun aWrongChecksumIsRejected() {
        assertTrue(runCatching { CompanionPackage.verify(fap(CompanionFirmware.Doctor006), "0".repeat(64)) }.isFailure)
    }

    @Test fun expectedDigestNeedsExactlyOneMatchingLine() {
        val withoutDoctor = checksums.lineSequence()
            .filterNot { it.contains(CompanionFirmware.Doctor006.assetPath) }.joinToString("\n")
        assertTrue(runCatching { CompanionPackage.expectedDigest(withoutDoctor, CompanionFirmware.Doctor006) }.isFailure)
    }

    @Test fun nonFapBytesAreRejected() {
        assertTrue("zeroed bytes are not an ELF", runCatching { CompanionPackage.manifest(ByteArray(200)) }.isFailure)
        assertTrue("too small", runCatching { CompanionPackage.manifest(ByteArray(10)) }.isFailure)
        val real = fap(CompanionFirmware.Doctor006)
        assertTrue("a truncated FAP has no readable section table",
            runCatching { CompanionPackage.manifest(real.copyOf(60)) }.isFailure)
    }
}
