package com.pockethost.app.embedded

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TermuxIndexTest {

    private val base = "https://packages.termux.dev/apt/termux-main/"

    private val index = """
        Package: libtalloc
        Version: 2.5.0
        Filename: pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb
        SHA256: 556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7

        Package: proot-distro
        Version: 4.0
        Filename: pool/main/p/proot-distro/proot-distro_4.0_all.deb
        SHA256: 1111

        Package: proot
        Version: 5.1.107.105
        Filename: pool/main/p/proot/proot_5.1.107.105_aarch64.deb
        SHA256: da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439
    """.trimIndent()

    @Test
    fun outdatedPinnedVersionResolvesToCurrent() {
        assertEquals(
            base + "pool/main/p/proot/proot_5.1.107.105_aarch64.deb",
            EmbeddedBootstrap.resolveDebUrl(index, base + "pool/main/p/proot/proot_5.1.107.96_aarch64.deb")
        )
    }

    @Test
    fun exactPackageNameOnly() {
        // "proot" must not match "proot-distro"
        val url = EmbeddedBootstrap.resolveDebUrl(index, base + "pool/main/p/proot/proot_1_aarch64.deb")
        assertEquals(base + "pool/main/p/proot/proot_5.1.107.105_aarch64.deb", url)
    }

    @Test
    fun unknownPackage() {
        assertNull(EmbeddedBootstrap.resolveDebUrl(index, base + "pool/main/x/xz/xz_1_aarch64.deb"))
    }

    @Test
    fun shaOfResolvedFile() {
        assertEquals(
            "da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439",
            EmbeddedBootstrap.findDebSha256(index, "pool/main/p/proot/proot_5.1.107.105_aarch64.deb")
        )
    }
}
