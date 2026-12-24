/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.cast

import android.app.Application
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DlnaWireTest {
    private val here = "http://192.168.1.20:38400/MediaServer/rendererdevicedesc.xml"

    @Test
    fun `a television says what it is and where it takes its orders`() {
        val tv = DlnaDescription.read(FakeDlnaTv.DESCRIPTION, here)!!
        assertThat(tv.name).isEqualTo("Living Room TV")
        assertThat(tv.id).isEqualTo("uuid:11111111-2222-3333-4444-555555555555")
        // "Renderer" tells nobody anything.
        assertThat(tv.model).isNull()
        assertThat(tv.transport).isEqualTo(DlnaControls.Service(FakeDlnaTv.TRANSPORT, "http://192.168.1.20:38400/control/transport"))
        assertThat(tv.rendering!!.url).isEqualTo("http://192.168.1.20:38400/control/rendering")
        assertThat(tv.connections!!.url).isEqualTo("http://192.168.1.20:38400/control/connections")
    }

    @Test
    fun `the maker and the model are shown where there are any`() {
        val named = FakeDlnaTv.DESCRIPTION.replace("<manufacturer></manufacturer>", "<manufacturer>Samsung Electronics</manufacturer>").replace("<modelName>Renderer<", "<modelName>UE40D6500<")
        assertThat(DlnaDescription.read(named, here)!!.model).isEqualTo("Samsung Electronics UE40D6500")
    }

    @Test
    fun `addresses count from the one that it gives for that`() {
        val based = FakeDlnaTv.DESCRIPTION.replace("<device>\n<deviceType>", "<URLBase>http://192.168.1.20:7676/</URLBase>\n<device>\n<deviceType>").replace(">/control/", ">control/")
        assertThat(DlnaDescription.read(based, here)!!.transport.url).isEqualTo("http://192.168.1.20:7676/control/transport")
    }

    @Test
    fun `orders only ever go to the television itself`() {
        val elsewhere = FakeDlnaTv.DESCRIPTION.replace(">/control/transport<", ">http://192.168.1.99/control/transport<")
        assertThat(DlnaDescription.read(elsewhere, here)).isNull()
        val base = FakeDlnaTv.DESCRIPTION.replace("<device>\n<deviceType>", "<URLBase>http://example.com/</URLBase>\n<device>\n<deviceType>")
        assertThat(DlnaDescription.read(base, here)).isNull()
    }

    @Test
    fun `the player may be one of several things in a box`() {
        val renderer = FakeDlnaTv.DESCRIPTION.substringAfter("</specVersion>").substringBefore("</root>")
        val box = "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device><deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType><friendlyName>Box</friendlyName>" +
            "<serviceList><service><serviceType>urn:example:service:Other:1</serviceType><controlURL>/other</controlURL></service></serviceList><deviceList>$renderer</deviceList></device></root>"
        assertThat(DlnaDescription.read(box, here)!!.name).isEqualTo("Living Room TV")
    }

    @Test
    fun `something that is no player is none`() {
        assertThat(DlnaDescription.read(FakeDlnaTv.DESCRIPTION.replace("MediaRenderer", "MediaServer"), here)).isNull()
        assertThat(DlnaDescription.read("<html><body>Hello", here)).isNull()
        assertThat(DlnaDescription.read("", here)).isNull()
    }

    @Test
    fun `televisions that write bad XML are understood too`() {
        val untidy = "\uFEFF\r\n" + FakeDlnaTv.DESCRIPTION.replace("Living Room TV", "Tom & Ann's TV") + "\u0000"
        val tv = DlnaDescription.read(untidy, here)
        // Whatever becomes of the name, it can be used.
        assertThat(tv).isNotNull()
        assertThat(tv!!.transport.url).endsWith("/control/transport")
    }

    @Test
    fun `it says what it plays`() {
        assertThat(dlnaTypes(FakeDlnaTv.SINK)).containsExactly(
            "image/jpeg", "audio/mpeg", "audio/wav", "audio/x-aac", "video/mp4", "video/x-mkv", "video/x-msvideo", "video/mpeg",
        ).inOrder()
        assertThat(playsVideo(dlnaTypes(FakeDlnaTv.SINK))).isTrue()
        assertThat(playsVideo(listOf("*"))).isTrue()
    }

    @Test
    fun `a speaker is no television, whatever it takes in ways of its own`() {
        val speaker = "http-get:*:audio/mp3:*,x-file-cifs:*:audio/mp3:*,http-get:*:application/vnd.apple.mpegURL:*,x-rincon:*:*:*,x-rincon-hdmi:*:video/mpeg:*"
        assertThat(playsVideo(dlnaTypes(speaker))).isFalse()
    }

    @Test
    fun `each kind of file goes by the television's own name for it`() {
        val tv = DlnaControls(DlnaControls.Service("t", "u"), null, dlnaTypes(FakeDlnaTv.SINK))
        assertThat(tv.nameFor("video/mp2t")).isEqualTo("video/mpeg")
        assertThat(tv.nameFor("video/x-matroska")).isEqualTo("video/x-mkv")
        assertThat(tv.nameFor("audio/aac")).isEqualTo("audio/x-aac")
        assertThat(tv.nameFor("video/mp4")).isEqualTo("video/mp4")
        // It didn't say, so it gets the usual one.
        val silent = DlnaControls(DlnaControls.Service("t", "u"))
        assertThat(silent.nameFor("video/mp2t")).isEqualTo("video/mpeg")
        assertThat(silent.nameFor("video/x-matroska")).isEqualTo("video/x-matroska")
        assertThat(silent.nameFor("video/webm")).isEqualTo("video/webm")
    }

    @Test
    fun `an order holds what is given to it, whatever that is`() {
        val media = CastMedia("http://192.168.1.5:40000/token/film.mkv?a=1&b=2", "video/x-mkv", "Tom & \"Jerry\" <1>\u0001", live = false)
        val text = Soap.order(FakeDlnaTv.TRANSPORT, "SetAVTransportURI", listOf("InstanceID" to "0", "CurrentURI" to media.url, "CurrentURIMetaData" to Didl.describe(media)))
        val order = XmlNode.parse(text)!!.all().first { it.name == "SetAVTransportURI" }
        assertThat(order.textOf("InstanceID")).isEqualTo("0")
        assertThat(order.textOf("CurrentURI")).isEqualTo(media.url)
        // The description is a message in the message.
        val item = XmlNode.parse(order.textOf("CurrentURIMetaData")!!)!!.child("item")!!
        assertThat(item.textOf("title")).isEqualTo("Tom & \"Jerry\" <1>")
        assertThat(item.textOf("class")).isEqualTo("object.item.videoItem")
        assertThat(item.textOf("res")).isEqualTo(media.url)
        assertThat(order.textOf("CurrentURIMetaData")).contains("protocolInfo=\"http-get:*:video/x-mkv:DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\"")
    }

    @Test
    fun `nobody is told that a channel can be moved about in`() {
        assertThat(Didl.describe(CastMedia("http://a/b", "video/mpeg", "News", live = true))).contains(":video/mpeg:DLNA.ORG_OP=00;")
        assertThat(Didl.describe(CastMedia("http://a/b", "audio/mpeg", "", live = true))).contains("<upnp:class>object.item.audioItem.musicTrack<")
    }

    @Test
    fun `a television is told how long a film lasts, if that is known`() {
        val film = CastMedia("http://a/b", "video/mp4", "A film", live = false)
        assertThat(Didl.describe(film)).doesNotContain("duration")
        assertThat(Didl.describe(film.copy(lengthSeconds = 5_400.0))).contains(" duration=\"01:30:00\">http://a/b<")
        // From where it begins.
        assertThat(Didl.describe(film.copy(lengthSeconds = 5_400.0, fromSeconds = 1_800.0))).contains(" duration=\"01:00:00\"")
        assertThat(Didl.describe(film.copy(live = true, lengthSeconds = 5_400.0))).doesNotContain("duration")
    }

    @Test
    fun `answers are read by name`() {
        val answer = "<?xml version=\"1.0\"?><SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><SOAP-ENV:Body>" +
            "<m:GetTransportInfoResponse xmlns:m=\"${FakeDlnaTv.TRANSPORT}\"><CurrentTransportState> PLAYING </CurrentTransportState><CurrentSpeed>1</CurrentSpeed></m:GetTransportInfoResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>"
        assertThat(Soap.answer(answer, "GetTransportInfo")).containsExactly("CurrentTransportState", "PLAYING", "CurrentSpeed", "1")
        assertThat(Soap.answer("", "Play")).isEmpty()
    }

    @Test
    fun `a refusal says why, even if it comes as an ordinary answer`() {
        val no = "<s:Envelope xmlns:s=\"x\"><s:Body><s:Fault><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>714</errorCode><errorDescription>Illegal MIME-type</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"
        assertThat(Soap.refusal(no, 500).code).isEqualTo(714)
        assertThat(assertThrows(Soap.Fault::class.java) { Soap.answer(no, "Play") }.message).contains("Illegal MIME-type")
        assertThat(Soap.refusal("<html>Not here", 404).code).isEqualTo(404)
    }

    @Test
    fun `places in a film are written the way televisions write them`() {
        assertThat(Didl.clock(0.0)).isEqualTo("00:00:00")
        assertThat(Didl.clock(3_725.9)).isEqualTo("01:02:05")
        assertThat(Didl.clock(-4.0)).isEqualTo("00:00:00")
        assertThat(Didl.seconds("1:02:05")).isEqualTo(3_725.0)
        assertThat(Didl.seconds("01:02:05.500")).isEqualTo(3_725.5)
        for (none in listOf(null, "", "NOT_IMPLEMENTED", "12", "-1:00:00", "a:b:c")) assertThat(Didl.seconds(none)).isNull()
    }

    @Test
    fun `only an answer to the question is one`() {
        val answer = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nLocation: http://192.168.1.20:38400/desc.xml\r\n\r\n"
        assertThat(DlnaDiscovery.location(answer)).isEqualTo("http://192.168.1.20:38400/desc.xml")
        assertThat(DlnaDiscovery.location(answer.replace("HTTP/1.1 200 OK", "NOTIFY * HTTP/1.1"))).isNull()
        assertThat(DlnaDiscovery.location(answer.replace("http://", "file://"))).isNull()
        assertThat(DlnaDiscovery.location("")).isNull()
    }
}
