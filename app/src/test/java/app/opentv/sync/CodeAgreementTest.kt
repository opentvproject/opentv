/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.sync

import com.google.common.truth.Truth.assertThat
import java.math.BigInteger
import org.junit.Test

class CodeAgreementTest {

    private fun number(hex: String) = BigInteger(hex, 16)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private class Published(
        val first: String, val second: String, val w: String, val x: String, val y: String,
        val key: String, val firstProof: String, val secondProof: String,
    )

    /** From RFC 9382, appendix B. */
    private val published = listOf(
        Published(
            "server", "client",
            w = "2ee57912099d31560b3a44b1184b9b4866e904c49d12ac5042c97dca461b1a5f",
            x = "43dd0fd7215bdcb482879fca3220c6a968e66d70b1356cac18bb26c84a78d729",
            y = "dcb60106f276b02606d8ef0a328c02e4b629f84f89786af5befb0bc75b6e66be",
            key = "0e0672dc86f8e45565d338b0540abe69",
            firstProof = "58ad4aa88e0b60d5061eb6b5dd93e80d9c4f00d127c65b3b35b1b5281fee38f0",
            secondProof = "d3e2e547f1ae04f2dbdbf0fc4b79f8ecff2dff314b5d32fe9fcef2fb26dc459b",
        ),
        Published(
            "", "client",
            w = "0548d8729f730589e579b0475a582c1608138ddf7054b73b5381c7e883e2efae",
            x = "403abbe3b1b4b9ba17e3032849759d723939a27a27b9d921c500edde18ed654b",
            y = "903023b6598908936ea7c929bd761af6039577a9c3f9581064187c3049d87065",
            key = "642f05c473c2cd79909f9a841e2f30a7",
            firstProof = "47d29e6666af1b7dd450d571233085d7a9866e4d49d2645e2df975489521232b",
            secondProof = "3313c5cefc361d27fb16847a91c2a73b766ffa90a4839122a9b70a2f6bd1d6df",
        ),
    )

    @Test
    fun `both sides get what the standard says they get`() {
        for (it in published) {
            val a = CodeAgreement(first = true, it.first, it.second, number(it.w), number(it.x))
            val b = CodeAgreement(first = false, it.first, it.second, number(it.w), number(it.y))
            val forA = a.agree(b.message)!!
            val forB = b.agree(a.message)!!
            for (agreed in listOf(forA, forB)) assertThat(agreed.key.hex()).isEqualTo(it.key)
            assertThat(listOf(forA.proof.hex(), forA.expected.hex())).containsExactly(it.firstProof, it.secondProof).inOrder()
            assertThat(listOf(forB.proof.hex(), forB.expected.hex())).containsExactly(it.secondProof, it.firstProof).inOrder()
        }
    }

    private fun two(code: String, other: String): Pair<CodeAgreement.Agreed, CodeAgreement.Agreed> {
        val a = CodeAgreement(first = true, "new", "old", CodeAgreement.numberFor(code))
        val b = CodeAgreement(first = false, "new", "old", CodeAgreement.numberFor(other))
        return a.agree(b.message)!! to b.agree(a.message)!!
    }

    @Test
    fun `the same code gives the same key, and another one each time`() {
        val keys = List(3) {
            val (a, b) = two("042913", "042913")
            assertThat(a.key).isEqualTo(b.key)
            assertThat(a.proof).isEqualTo(b.expected)
            assertThat(b.proof).isEqualTo(a.expected)
            a.key.hex()
        }
        assertThat(keys.toSet()).hasSize(3)
    }

    @Test
    fun `with another code nothing fits`() {
        val (a, b) = two("042913", "042914")
        assertThat(a.key).isNotEqualTo(b.key)
        assertThat(a.proof).isNotEqualTo(b.expected)
        assertThat(b.proof).isNotEqualTo(a.expected)
    }

    @Test
    fun `what is no point of the curve is refused`() {
        val a = CodeAgreement(first = true, "new", "old", CodeAgreement.numberFor("042913"))
        val off = a.message.copyOf().also { it[40] = (it[40] + 1).toByte() }
        for (bad in listOf(ByteArray(0), byteArrayOf(0), ByteArray(65), off, a.message.copyOf(64), "hello".toByteArray())) assertThat(a.agree(bad)).isNull()
    }
}
