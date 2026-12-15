package com.novaprofiles.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novaprofiles.app.data.AppDatabase
import com.novaprofiles.app.data.Profile
import com.novaprofiles.app.data.ProfileRepository
import com.novaprofiles.app.util.ProfileExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

class ProfileViewModel(application: Application) : AndroidViewModel(application) {
    // DDG port: no NovaProfileApp Application class in this fork — the
    // repository is built straight from the Room database singleton.
    private val repo: ProfileRepository =
        ProfileRepository(AppDatabase.getInstance(application).profileDao())

    val query = MutableStateFlow("")
    val selectedFolder = MutableStateFlow("All")
    val showTrash = MutableStateFlow(false)

    val profiles: StateFlow<List<Profile>> = combine(
        repo.allProfiles, query, selectedFolder
    ) { list, q, folder ->
        list.filter { p ->
            (folder == "All" || p.folder == folder) &&
                (q.isBlank() || p.name.contains(q, true) || p.folder.contains(q, true) ||
                    p.tags.contains(q, true) || p.proxyCountry.contains(q, true))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val trashProfiles: StateFlow<List<Profile>> = repo.trash
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<String>> = repo.folders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val proxyCheckResult = MutableStateFlow<String?>(null)
    val importResult = MutableStateFlow<String?>(null)
    val exportResult = MutableStateFlow<String?>(null)

    fun create(profile: Profile) = viewModelScope.launch {
        repo.create(profile)
    }

    fun update(profile: Profile) = viewModelScope.launch {
        repo.update(profile)
    }

    // v2.6: suspending update — the Run-time location re-sync must land
    // in the DB before BrowserActivity reads the profile by id, or the
    // browser opens with the stale timezone.
    suspend fun updateNow(profile: Profile) {
        repo.update(profile)
    }

    // v2.8.19: direct load by id for the post-restart auto-run — the
    // profiles Flow starts empty on a fresh process and only emits
    // after Room's first query.
    suspend fun getProfile(id: Long): Profile? = repo.getById(id)

    /**
     * Bulk create: [count] profiles with random fingerprints and
     * rotating device templates. Saved proxies are assigned
     * round-robin when [assignProxies] is on. Stops at the
     * 25-profile cap.
     */
    fun bulkCreate(
        count: Int,
        assignProxies: Boolean,
        savedProxies: List<com.novaprofiles.app.util.ProxyEntry>
    ) = viewModelScope.launch {
        val existing = profiles.value
        val room = (25 - existing.size).coerceAtLeast(0)
        val toCreate = count.coerceAtMost(room)
        val templates = Profile.DEVICE_TEMPLATES
        val base = existing.size
        for (i in 0 until toCreate) {
            var p = Profile.randomFingerprint(
                Profile(name = "Profile ${base + i + 1}")
            )
            p = Profile.applyTemplate(p, templates[i % templates.size])
            if (assignProxies && savedProxies.isNotEmpty()) {
                val entry = savedProxies[i % savedProxies.size]
                val token = entry.country.substringBefore(" \u2022").trim()
                val code = if (token.length == 2 && token.all { it.isLetter() }) {
                    token.uppercase()
                } else {
                    ""
                }
                val cs = if (code.isNotEmpty()) Profile.countrySettings(code) else null
                p = p.copy(
                    proxyMode = entry.mode,
                    proxyHost = entry.host,
                    proxyPort = entry.port,
                    proxyUser = entry.user,
                    proxyPass = entry.pass,
                    proxyCountry = code,
                    timezone = entry.lastTimezone.ifBlank { p.timezone },
                    language = cs?.language ?: p.language,
                    latitude = if (entry.lastLat != 0.0) entry.lastLat else p.latitude,
                    longitude = if (entry.lastLon != 0.0) entry.lastLon else p.longitude
                )
            }
            repo.create(p)
        }
    }

    fun duplicate(profile: Profile) = viewModelScope.launch {
        repo.duplicate(profile)
    }

    fun moveToTrash(profile: Profile) = viewModelScope.launch {
        repo.moveToTrash(profile)
    }

    fun restore(profile: Profile) = viewModelScope.launch {
        repo.restore(profile)
    }

    fun deleteForever(profile: Profile) = viewModelScope.launch {
        repo.deleteForever(profile)
    }

    fun markRun(id: Long) = viewModelScope.launch {
        repo.markRun(id)
    }

    fun exportAll(out: OutputStream, list: List<Profile>, destLabel: String? = null) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) { ProfileExport.export(list, out) }
            exportResult.value = if (destLabel != null) "Exported ${list.size} profile(s) to $destLabel."
            else "Exported ${list.size} profile(s)."
        } catch (e: Exception) {
            exportResult.value = "Export failed: ${e.message}"
        }
    }

    fun exportBackup(
        out: OutputStream,
        list: List<Profile>,
        proxies: List<com.novaprofiles.app.util.ProxyEntry>,
        password: String?,
        destLabel: String? = null
    ) = viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) {
                com.novaprofiles.app.util.ProfileExport.exportBackup(list, proxies, out, password)
            }
            exportResult.value = if (destLabel != null) {
                "Backup saved to $destLabel (${list.size} profiles, ${proxies.size} proxies)."
            } else {
                "Backup saved (${list.size} profiles, ${proxies.size} proxies)."
            }
        } catch (e: Exception) {
            exportResult.value = "Backup failed: ${e.message}"
        }
    }

    /** Imports a backup file; [password] is required for encrypted ones. */
    fun importBackup(
        bytes: ByteArray,
        password: String?,
        proxyStore: com.novaprofiles.app.util.ProxyStore,
        onWrongPassword: () -> Unit
    ) = viewModelScope.launch {
        try {
            val (imported, proxies) = withContext(Dispatchers.IO) {
                com.novaprofiles.app.util.ProfileExport.importBackup(bytes, password)
            }
            var n = 0
            for (p in imported) {
                repo.create(p)
                n++
            }
            val addedProxies = proxyStore.addAll(proxies)
            importResult.value = "Imported $n profile(s) and $addedProxies prox${if (addedProxies == 1) "y" else "ies"}."
        } catch (e: Exception) {
            if (com.novaprofiles.app.util.BackupCrypto.isEncrypted(bytes)) {
                onWrongPassword()
            } else {
                importResult.value = "Import failed: ${e.message}"
            }
        }
    }

    fun importFrom(input: InputStream) = viewModelScope.launch {
        try {
            val imported = withContext(Dispatchers.IO) { ProfileExport.import(input) }
            var n = 0
            for (p in imported) {
                repo.create(p)
                n++
            }
            importResult.value = "Imported $n profile(s)."
        } catch (e: Exception) {
            importResult.value = "Import failed: ${e.message}"
        }
    }

    /** Real proxy check: fetch the probe URL through the profile's proxy. */
    fun checkProxy(profile: Profile, probeUrl: String) = viewModelScope.launch {
        proxyCheckResult.value = "Checking…"
        val ok = withContext(Dispatchers.IO) {
            try {
                val proxy = when (profile.proxyMode) {
                    "HTTP" -> Proxy(
                        Proxy.Type.HTTP,
                        InetSocketAddress(profile.proxyHost, profile.proxyPort)
                    )
                    "SOCKS5" -> Proxy(
                        Proxy.Type.SOCKS,
                        InetSocketAddress(profile.proxyHost, profile.proxyPort)
                    )
                    else -> Proxy.NO_PROXY
                }
                val conn = URL(probeUrl).openConnection(proxy) as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty(
                    "User-Agent",
                    if (profile.userAgent.isNotBlank()) profile.userAgent
                    else Profile.defaultUserAgent(profile.userAgentPreset)
                )
                if (profile.proxyUser.isNotBlank()) {
                    val creds = android.util.Base64.encodeToString(
                        "${profile.proxyUser}:${profile.proxyPass}".toByteArray(),
                        android.util.Base64.NO_WRAP
                    )
                    conn.setRequestProperty("Proxy-Authorization", "Basic $creds")
                }
                val code = conn.responseCode
                conn.disconnect()
                code in 200..299
            } catch (e: Exception) {
                false
            }
        }
        proxyCheckResult.value = if (ok) "Proxy works ✓" else "Proxy failed ✗"
    }

    fun clearNotices() {
        proxyCheckResult.value = null
        importResult.value = null
        exportResult.value = null
    }
}
