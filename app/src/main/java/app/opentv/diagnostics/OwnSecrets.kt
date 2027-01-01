/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.diagnostics

import android.net.Uri
import app.opentv.core.ServiceLocator
import app.opentv.data.model.servers
import kotlinx.coroutines.flow.first

/** Whatever this viewer has told the app that leads to them or to their provider, see [CrashWords.withoutSecrets]. */
internal suspend fun ServiceLocator.Graph.ownSecrets(): Set<String> {
    val sources = database.sources().observeAll().first()
    val nfs = settings.nfs.value
    val addresses = sources.flatMap { it.servers + it.epgUrl } + database.epgFeeds().all().filterNot { it.builtIn }.map { it.url }
    val typedIn = sources.flatMap {
        listOf(it.name, it.username, it.password, it.macAddress, it.authToken, it.accountToken, it.serverUserId, it.serverId)
    } + listOf(settings.smbHost.value, settings.smbUser.value, settings.smbPassword.value, nfs.host, nfs.export)
    return (typedIn + addresses.flatMap(::partsOf)).mapNotNullTo(LinkedHashSet()) { it?.trim()?.ifEmpty { null } }
}

/** The server of [address], and the login if there is one in it. */
private fun partsOf(address: String?): List<String?> = runCatching {
    val uri = Uri.parse(address.orEmpty())
    val asked = if (uri.isHierarchical) LOGIN_NAMES.map(uri::getQueryParameter) else emptyList()
    listOf(uri.host) + uri.userInfo.orEmpty().split(':') + asked
}.getOrDefault(emptyList())

private val LOGIN_NAMES = listOf("username", "password", "user", "pass", "token", "key", "mac")
