/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.core

import android.content.Context
import android.content.SharedPreferences
import app.opentv.data.model.Channel
import app.opentv.data.model.StreamKind
import app.opentv.data.model.StremioAddon
import app.opentv.data.parser.LanguageDetector
import app.opentv.data.remote.ProviderServers
import app.opentv.recording.NfsConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The handful of user preferences that are not "data" (sources, guides) but "how the app
 * behaves". Backed by [android.content.SharedPreferences] rather than DataStore on purpose:
 * three flags read at composition time do not need an async, Flow-based store and the
 * ceremony that comes with it. Each setting is also mirrored into a [StateFlow] so Compose
 * recomposes the moment one changes.
 */
class AppSettings private constructor(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)

    // Local bookkeeping only. These values do not belong in a settings backup.
    internal val guideCache = context.applicationContext.getSharedPreferences("guide_cache", Context.MODE_PRIVATE)

    private val addonJson = Json { ignoreUnknownKeys = true }

    /** How the app chooses light vs dark. TV defaults to dark under [ThemeMode.SYSTEM]. */
    enum class ThemeMode { SYSTEM, DARK, LIGHT }

    private val _themeMode = MutableStateFlow(readThemeMode())
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    /**
     * Accent palette, independent of the light/dark appearance mode. [WALLPAPER] takes the colours
     * the phone makes of its wallpaper, where it does that (Android 12 and later).
     */
    enum class ColorTheme { BLUE, FOREST, AMBER, ROSE, TEAL, VIOLET, RED, ORANGE, GRAPHITE, WALLPAPER }

    private val _colorTheme = MutableStateFlow(readColorTheme())
    val colorTheme: StateFlow<ColorTheme> = _colorTheme.asStateFlow()

    fun setColorTheme(theme: ColorTheme) {
        prefs.edit().putString(KEY_COLOR_THEME, theme.name).apply()
        _colorTheme.value = theme
    }

    /** True black instead of nearly black, wherever the theme is dark: on an OLED screen those pixels are off. */
    private val _pureBlack = MutableStateFlow(prefs.getBoolean(KEY_PURE_BLACK, false))
    val pureBlack: StateFlow<Boolean> = _pureBlack.asStateFlow()

    fun setPureBlack(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PURE_BLACK, enabled).apply()
        _pureBlack.value = enabled
    }

    /** Hides Android's own bars everywhere, for a device that keeps them on screen. A player always does. */
    private val _fullScreen = MutableStateFlow(prefs.getBoolean(KEY_FULL_SCREEN, false))
    val fullScreen: StateFlow<Boolean> = _fullScreen.asStateFlow()

    fun setFullScreen(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FULL_SCREEN, enabled).apply()
        _fullScreen.value = enabled
    }

    /** Whether Back on the first page asks before it closes the app. */
    private val _askBeforeLeaving = MutableStateFlow(prefs.getBoolean(KEY_ASK_BEFORE_LEAVING, true))
    val askBeforeLeaving: StateFlow<Boolean> = _askBeforeLeaving.asStateFlow()

    fun setAskBeforeLeaving(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ASK_BEFORE_LEAVING, enabled).apply()
        _askBeforeLeaving.value = enabled
    }

    /**
     * Whether recording something asks for the permission to go on in the background, once each time the
     * app runs. Some devices have the page for it but never give it, and would be asked for ever.
     */
    private val _askAboutBackground = MutableStateFlow(prefs.getBoolean(KEY_ASK_ABOUT_BACKGROUND, true))
    val askAboutBackground: StateFlow<Boolean> = _askAboutBackground.asStateFlow()

    fun setAskAboutBackground(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ASK_ABOUT_BACKGROUND, enabled).apply()
        _askAboutBackground.value = enabled
    }

    /** Overall interface size, as a percentage. 100 preserves the app's own sizing. */
    private val _uiScalePercent = MutableStateFlow(readUiScalePercent())
    val uiScalePercent: StateFlow<Int> = _uiScalePercent.asStateFlow()

    fun setUiScalePercent(percent: Int) {
        val value = SizePercent.clamp(percent)
        prefs.edit().putInt(KEY_UI_SCALE_PERCENT, value).apply()
        _uiScalePercent.value = value
    }

    /**
     * Size of the guide and channel list alone, on top of the interface size: a big
     * television wants more rows on screen without the menus shrinking with them.
     */
    private val _guideScalePercent =
        MutableStateFlow(SizePercent.clamp(prefs.getInt(KEY_GUIDE_SCALE_PERCENT, SizePercent.DEFAULT)))
    val guideScalePercent: StateFlow<Int> = _guideScalePercent.asStateFlow()

    fun setGuideScalePercent(percent: Int) {
        val value = SizePercent.clamp(percent)
        prefs.edit().putInt(KEY_GUIDE_SCALE_PERCENT, value).apply()
        _guideScalePercent.value = value
    }

    /**
     * Which surface the app is being used on: the television, or the phone/tablet.
     *
     * The device usually can tell — a leanback feature, a television UI mode — but not
     * always: a Google TV stick that reports a phone profile, a phone driving a big screen
     * over HDMI, a tablet in a dock. Guessing wrong is expensive, because the two surfaces
     * want different things: a television is driven by a d-pad, wants a category folder to
     * open as a plain list and wants a way to blank the picture with the programme still
     * playing; a phone is driven by a finger and wants neither.
     *
     * So the app asks, once, and remembers the answer. Until it is answered, the device's
     * own opinion stands.
     */
    enum class AppMode { TV, PHONE }

    private val _appMode = MutableStateFlow(readAppMode(context))
    val appMode: StateFlow<AppMode> = _appMode.asStateFlow()

    fun setAppMode(mode: AppMode) {
        prefs.edit().putString(KEY_APP_MODE, mode.name).apply()
        _appMode.value = mode
        // The guide's live preview follows the surface until the viewer picks for themselves.
        if (!prefs.contains(KEY_PREVIEW_VIDEO)) _guidePreviewVideo.value = mode == AppMode.TV
        _guideVideo.value = guideHasVideo()
    }

    /**
     * How the live-TV channel list is laid out: the scrolling EPG time-[ChannelLayout.GRID], or a
     * compact one-channel-per-row [ChannelLayout.LIST] (logo, name, now/next) for people who find
     * the full grid busy. Defaults to the grid.
     */
    enum class ChannelLayout { GRID, LIST }

    private val _channelLayout = MutableStateFlow(readChannelLayout())
    val channelLayout: StateFlow<ChannelLayout> = _channelLayout.asStateFlow()

    /** Which channel the guide's video pane plays while focus moves through the guide. */
    enum class GuidePreviewMode { CURRENT_CHANNEL, HIGHLIGHTED_CHANNEL }

    private val _guidePreviewMode = MutableStateFlow(readGuidePreviewMode())
    val guidePreviewMode: StateFlow<GuidePreviewMode> = _guidePreviewMode.asStateFlow()

    /**
     * How channels from playlists are displayed: [PlaylistMode.ORIGINAL] keeps all channels,
     * original verbatim names, and categories separate as in the playlist; [PlaylistMode.MERGED]
     * folds quality variants (HD/SD/FHD) into a single row and cleans names.
     */
    enum class PlaylistMode { ORIGINAL, MERGED }

    private val _playlistMode = MutableStateFlow(readPlaylistMode())
    val playlistMode: StateFlow<PlaylistMode> = _playlistMode.asStateFlow()

    /** Whether embedded subtitles/closed captions are shown when a stream carries them. */
    private val _subtitlesEnabled = MutableStateFlow(prefs.getBoolean(KEY_SUBTITLES, true))
    val subtitlesEnabled: StateFlow<Boolean> = _subtitlesEnabled.asStateFlow()

    /**
     * Type with the TV's own keyboard instead of the app's d-pad one. Off by default: plenty of
     * TV keyboards are worse with a remote, but they are the only way to other alphabets,
     * lower case and voice typing.
     */
    private val _systemKeyboard = MutableStateFlow(prefs.getBoolean(KEY_SYSTEM_KEYBOARD, false))
    val systemKeyboard: StateFlow<Boolean> = _systemKeyboard.asStateFlow()

    /**
     * Search also finds what the viewer hid: channels hidden one by one and Movies or Shows
     * categories hidden from their tabs. Off by default, so hiding means hidden (#145). Categories
     * behind the PIN and switched-off Live categories stay out either way.
     */
    private val _searchIncludeHidden = MutableStateFlow(prefs.getBoolean(KEY_SEARCH_INCLUDE_HIDDEN, false))
    val searchIncludeHidden: StateFlow<Boolean> = _searchIncludeHidden.asStateFlow()

    enum class LiveClock { OFF, TOP_LEFT, TOP_RIGHT }

    private val _liveClock = MutableStateFlow(
        LiveClock.entries.firstOrNull { it.name == prefs.getString(KEY_LIVE_CLOCK, null) } ?: LiveClock.OFF,
    )
    val liveClock: StateFlow<LiveClock> = _liveClock.asStateFlow()

    fun setLiveClock(position: LiveClock) {
        prefs.edit().putString(KEY_LIVE_CLOCK, position.name).apply()
        _liveClock.value = position
    }

    /** The live stream-health readout over the picture. Off until asked for. */
    private val _statsOverlayEnabled = MutableStateFlow(prefs.getBoolean(KEY_STATS_OVERLAY, false))
    val statsOverlayEnabled: StateFlow<Boolean> = _statsOverlayEnabled.asStateFlow()

    /**
     * When a stream keeps buffering, move to a better copy of the same channel without asking.
     * On by default: a picture that keeps freezing is worse than one that changes copy, the switch
     * is announced on screen, and one press of OK undoes it. Off, the app offers the switch and
     * the viewer decides.
     */
    private val _autoSwitchOnBuffering = MutableStateFlow(prefs.getBoolean(KEY_AUTO_SWITCH, true))
    val autoSwitchOnBuffering: StateFlow<Boolean> = _autoSwitchOnBuffering.asStateFlow()

    /**
     * Whether the measurements from "Optimise streams" decide which copy of a channel opens. On by
     * default because it changes nothing until there are measurements; switching it off is the undo.
     */
    private val _useOptimisedCopies = MutableStateFlow(prefs.getBoolean(KEY_USE_OPTIMISED, true))
    val useOptimisedCopies: StateFlow<Boolean> = _useOptimisedCopies.asStateFlow()

    fun setUseOptimisedCopies(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_OPTIMISED, enabled).apply()
        _useOptimisedCopies.value = enabled
    }

    /** `favourites`, `categories` or `all`: which channels an optimise run tests. */
    private val _optimiseScope = MutableStateFlow(prefs.getString(KEY_OPTIMISE_SCOPE, null) ?: "favourites")
    val optimiseScope: StateFlow<String> = _optimiseScope.asStateFlow()

    fun setOptimiseScope(scope: String) {
        prefs.edit().putString(KEY_OPTIMISE_SCOPE, scope).apply()
        _optimiseScope.value = scope
    }

    /** The categories chosen for the `categories` scope, as [categoryKey]s, or from before 0.16 as their ids alone. */
    private val _optimiseCategories =
        MutableStateFlow(prefs.getStringSet(KEY_OPTIMISE_CATS, emptySet())!!.toSet())
    val optimiseCategories: StateFlow<Set<String>> = _optimiseCategories.asStateFlow()

    fun setOptimiseCategories(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_OPTIMISE_CATS, ids).apply()
        _optimiseCategories.value = ids.toSet()
    }

    private val _optimiseNightly = MutableStateFlow(prefs.getBoolean(KEY_OPTIMISE_NIGHTLY, false))
    val optimiseNightly: StateFlow<Boolean> = _optimiseNightly.asStateFlow()

    fun setOptimiseNightly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OPTIMISE_NIGHTLY, enabled).apply()
        _optimiseNightly.value = enabled
    }

    fun setSystemKeyboard(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SYSTEM_KEYBOARD, enabled).apply()
        _systemKeyboard.value = enabled
    }

    fun setSearchIncludeHidden(include: Boolean) {
        prefs.edit().putBoolean(KEY_SEARCH_INCLUDE_HIDDEN, include).apply()
        _searchIncludeHidden.value = include
    }

    fun setStatsOverlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STATS_OVERLAY, enabled).apply()
        _statsOverlayEnabled.value = enabled
    }

    fun setAutoSwitchOnBuffering(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SWITCH, enabled).apply()
        _autoSwitchOnBuffering.value = enabled
    }

    /**
     * How much video the player keeps buffered.
     *
     * The setting exists because the right answer is different on every box: one is short of
     * memory and would rather start quickly, another is on a bad line and would rather wait.
     * It applies to ordinary playback — the guide preview, the DVR window and a recording
     * still being written keep their own tuning, which is measured for what they do.
     */
    private val _bufferPreset = MutableStateFlow(savedBufferPreset(context))
    val bufferPreset: StateFlow<BufferPreset> = _bufferPreset.asStateFlow()

    fun setBufferPreset(preset: BufferPreset) {
        prefs.edit().putString(KEY_BUFFER_PRESET, preset.name).apply()
        _bufferPreset.value = preset
    }

    /**
     * Which decoder the player reaches for. AUTO leaves it to the platform, which is right
     * almost always; SOFTWARE_FIRST is the escape hatch for a box whose hardware decoder
     * mangles a particular codec.
     */
    private val _decoderPreference = MutableStateFlow(savedDecoderPreference(context))
    val decoderPreference: StateFlow<DecoderPreference> = _decoderPreference.asStateFlow()

    fun setDecoderPreference(preference: DecoderPreference) {
        prefs.edit().putString(KEY_DECODER, preference.name).apply()
        _decoderPreference.value = preference
    }

    /**
     * Whether the selected channel plays live inside the guide's preview pane.
     *
     * Until the viewer chooses, a television plays it and a phone does not: on a TV the preview is
     * what makes the guide feel alive, while on a phone it is a second stream over mobile data
     * that nobody asked for. Once set either way the choice is kept, whichever surface is in use.
     */
    private val _guidePreviewVideo =
        MutableStateFlow(prefs.getBoolean(KEY_PREVIEW_VIDEO, _appMode.value == AppMode.TV))
    val guidePreviewVideo: StateFlow<Boolean> = _guidePreviewVideo.asStateFlow()

    // A tuner may use the right time zone for its clock but a different city's listings.
    // An explicit empty region means all regions. A missing preference follows the device.
    fun antennaRegion(feedId: Long): String? = prefs.getString("$KEY_ANTENNA_REGION$feedId", null)

    fun setAntennaRegion(feedId: Long, region: String) {
        prefs.edit().putString("$KEY_ANTENNA_REGION$feedId", region).apply()
    }

    private val _delayedGuides = MutableStateFlow(prefs.getStringSet(KEY_DELAYED_GUIDES, null).orEmpty().toSet())
    val delayedGuides: StateFlow<Set<String>> = _delayedGuides.asStateFlow()

    fun setDelayedGuide(key: String, enabled: Boolean) {
        val keys = if (enabled) _delayedGuides.value + key else _delayedGuides.value - key
        prefs.edit().putStringSet(KEY_DELAYED_GUIDES, keys).apply()
        _delayedGuides.value = keys
    }

    private val _idleAntennaGuide = MutableStateFlow(prefs.getBoolean(KEY_IDLE_ANTENNA_GUIDE, false))
    val idleAntennaGuide: StateFlow<Boolean> = _idleAntennaGuide.asStateFlow()

    fun setIdleAntennaGuide(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_IDLE_ANTENNA_GUIDE, enabled).apply()
        _idleAntennaGuide.value = enabled
    }

    /**
     * Lite mode, for a device with little memory: the guide shows no moving picture, whatever updates by
     * itself waits while something plays (see [app.opentv.data.work.QuietTime]), and Multiview stops at two.
     */
    private val _liteMode = MutableStateFlow(readLiteMode(context))
    val liteMode: StateFlow<Boolean> = _liteMode.asStateFlow()

    /** Whether the guide does show a moving picture: as chosen in [guidePreviewVideo], but never in Lite mode. */
    private val _guideVideo = MutableStateFlow(guideHasVideo())
    val guideVideo: StateFlow<Boolean> = _guideVideo.asStateFlow()

    private fun guideHasVideo() = _guidePreviewVideo.value && !_liteMode.value

    /** Whether the guide preview plays sound (off by default — quieter while browsing). */
    private val _guidePreviewSound = MutableStateFlow(prefs.getBoolean(KEY_PREVIEW_SOUND, false))
    val guidePreviewSound: StateFlow<Boolean> = _guidePreviewSound.asStateFlow()

    /**
     * Whether the guide and channel list draw programme progress bars and per-channel strength
     * marks. On by default; switching them off keeps the guide lighter on a slow box (issue #72).
     */
    private val _guideIndicators = MutableStateFlow(prefs.getBoolean(KEY_GUIDE_INDICATORS, true))
    val guideIndicators: StateFlow<Boolean> = _guideIndicators.asStateFlow()

    private val _guideAppearance = MutableStateFlow(
        GuideAppearance(
            hours = prefs.getInt(KEY_GUIDE_HOURS, 0).takeIf { it in 2..4 } ?: 0,
            logos = prefs.getBoolean(KEY_GUIDE_LOGOS, true),
            twoLines = prefs.getBoolean(KEY_GUIDE_TWO_LINES, true),
            highlight = prefs.getBoolean(KEY_GUIDE_HIGHLIGHT, true),
            timeLine = prefs.getBoolean(KEY_GUIDE_TIME_LINE, false),
            wrapNames = prefs.getBoolean(KEY_GUIDE_WRAP_NAMES, false),
            outline = prefs.getBoolean(KEY_GUIDE_OUTLINE, false),
        ),
    )
    val guideAppearance = _guideAppearance.asStateFlow()

    /** Whether choosing a channel in the guide first shows what is on there, and only the second time plays it (issue #152). */
    private val _guideDescriptionFirst = MutableStateFlow(prefs.getBoolean(KEY_GUIDE_DESCRIPTION_FIRST, false))
    val guideDescriptionFirst: StateFlow<Boolean> = _guideDescriptionFirst.asStateFlow()

    /**
     * Whether Live TV on a wide screen gives its room to channels and descriptions: lower rows, a
     * pane without the channel's name and the next programme, no side menu in sight (issue #162).
     */
    private val _compactGuide = MutableStateFlow(prefs.getBoolean(KEY_COMPACT_GUIDE, false))
    val compactGuide: StateFlow<Boolean> = _compactGuide.asStateFlow()

    /** Whether channels have their numbers in front of them, in the guide and in the channel lists (issue #175). */
    private val _channelNumbers = MutableStateFlow(prefs.getBoolean(KEY_CHANNEL_NUMBERS, true))
    val channelNumbers: StateFlow<Boolean> = _channelNumbers.asStateFlow()

    /** Whether the remote goes on at the other end of a list of channels, the guide's or the player's, instead of stopping (issue #174). */
    private val _guideGoesRound = MutableStateFlow(prefs.getBoolean(KEY_GUIDE_GOES_ROUND, false))
    val guideGoesRound: StateFlow<Boolean> = _guideGoesRound.asStateFlow()

    /** The profile whose watch history is active. Defaults to the built-in profile (id 1). */
    private val _activeProfileId = MutableStateFlow(prefs.getLong(KEY_ACTIVE_PROFILE, 1L))
    val activeProfileId: StateFlow<Long> = _activeProfileId.asStateFlow()

    fun setActiveProfile(id: Long) {
        prefs.edit().putLong(KEY_ACTIVE_PROFILE, id).apply()
        _activeProfileId.value = id
    }

    // ---- Parental controls -------------------------------------------------------------------

    /** Whether a parental PIN is set. The PIN itself is only ever stored as a salted hash. */
    private val _pinIsSet = MutableStateFlow(prefs.getString(KEY_PIN_HASH, null) != null)
    val pinIsSet: StateFlow<Boolean> = _pinIsSet.asStateFlow()

    /** Category group keys the user has marked adult/hidden. */
    private val _hiddenCategories =
        MutableStateFlow(prefs.getStringSet(KEY_HIDDEN_CATS, emptySet())!!.toSet())
    val hiddenCategories: StateFlow<Set<String>> = _hiddenCategories.asStateFlow()

    /**
     * Session unlock. Deliberately *not* persisted: revealing hidden categories lasts until the
     * app is next launched, so a child restarting the app is back behind the lock.
     */
    private val _hiddenUnlocked = MutableStateFlow(false)
    val hiddenUnlocked: StateFlow<Boolean> = _hiddenUnlocked.asStateFlow()

    fun setPin(pin: String) {
        prefs.edit().putString(KEY_PIN_HASH, hashPin(pin)).apply()
        _pinIsSet.value = true
    }

    fun clearPin() {
        prefs.edit().remove(KEY_PIN_HASH).apply()
        _pinIsSet.value = false
        _hiddenUnlocked.value = true
    }

    fun verifyPin(pin: String): Boolean {
        val stored = prefs.getString(KEY_PIN_HASH, null) ?: return true
        return stored == hashPin(pin)
    }

    fun setHiddenCategories(keys: Set<String>) {
        prefs.edit().putStringSet(KEY_HIDDEN_CATS, keys).apply()
        _hiddenCategories.value = keys.toSet()
    }

    fun setHiddenUnlocked(unlocked: Boolean) {
        _hiddenUnlocked.value = unlocked
    }

    // ---- PIN-locked channels (issue #126) ----------------------------------------------------

    /**
     * Live channels that play only after the parental PIN, as [channelLockKey]s (`sourceId|streamId`:
     * the provider's stream id is stable across refreshes, unlike the row id). Unlike a hidden
     * category a locked channel stays in the guide; it is the picture and sound that wait for the PIN.
     * A lock only bites while a PIN is set (see [needsPin]).
     */
    private val _lockedChannels =
        MutableStateFlow(prefs.getStringSet(KEY_LOCKED_CHANNELS, emptySet())!!.toSet())
    val lockedChannels: StateFlow<Set<String>> = _lockedChannels.asStateFlow()

    /** Lock (or unlock) every copy in [channels]. Thread-safe. */
    @Synchronized
    fun setChannelsLocked(channels: Collection<Channel>, locked: Boolean) {
        val keys = channels.map { channelLockKey(it.sourceId, it.streamId) }
        val next = if (locked) _lockedChannels.value + keys else _lockedChannels.value - keys.toSet()
        if (next == _lockedChannels.value) return
        prefs.edit().putStringSet(KEY_LOCKED_CHANNELS, next).apply()
        _lockedChannels.value = next
    }

    /** Whether [channel] is marked locked, whether or not a PIN is set. */
    fun isChannelLocked(channel: Channel): Boolean =
        channelLockKey(channel.sourceId, channel.streamId) in _lockedChannels.value

    /**
     * The channel unlocked by the last correct PIN, every copy of it. Never saved: it lasts only until
     * something else is tuned (see [noteTuned]), so leaving the channel locks it again.
     */
    @Volatile private var unlockedChannelIds: Set<Long> = emptySet()

    /** Whether playing [channel] has to ask for the PIN first. */
    fun needsPin(channel: Channel): Boolean =
        _pinIsSet.value && channel.id !in unlockedChannelIds && isChannelLocked(channel)

    /** After a correct PIN: [ids] (the channel and its other copies) play until something else is tuned. */
    fun unlockChannel(ids: Collection<Long>) {
        unlockedChannelIds = ids.toSet()
    }

    /** Something is being tuned: anything but the unlocked channel locks that channel again. */
    fun noteTuned(channelId: Long) {
        if (channelId !in unlockedChannelIds) unlockedChannelIds = emptySet()
    }

    // ---- A decoder of their own for some channels (issue #156) --------------------------------

    /**
     * Channels whose picture is to come from a certain decoder, whatever [decoderPreference] says, as
     * [channelLockKey]s with the [ChannelDecoder] behind them. Each copy of a channel has its own: what
     * a box gets wrong is that one stream.
     */
    private var channelDecoders: Set<String> = prefs.getStringSet(KEY_CHANNEL_DECODERS, emptySet())!!.toSet()

    /** The decoder the viewer wants for [channel], or null if that is as in the settings. */
    @Synchronized
    fun decoderFor(channel: Channel): ChannelDecoder? =
        if (channelDecoders.isEmpty()) null else ChannelDecoder.entries.firstOrNull { decoderKey(channel, it) in channelDecoders }

    @Synchronized
    fun setDecoderFor(channel: Channel, decoder: ChannelDecoder?) {
        channelDecoders = channelDecoders - ChannelDecoder.entries.map { decoderKey(channel, it) }.toSet() +
            listOfNotNull(decoder?.let { decoderKey(channel, it) })
        prefs.edit().putStringSet(KEY_CHANNEL_DECODERS, channelDecoders).apply()
    }

    private fun decoderKey(channel: Channel, decoder: ChannelDecoder) = "${channelLockKey(channel.sourceId, channel.streamId)}|${decoder.name}"

    // ---- Decluttered (switched-off) categories -----------------------------------------------

    /**
     * Live categories the user switched off entirely, as [categoryKey]s (`sourceId|categoryId` —
     * a category id is only unique within its source). Unlike the PIN-locked adult list above
     * there's no unlock: these are categories the user simply never watches, so their channels are
     * never loaded into the guide, search or favourites. Only the channel managers (TV and web)
     * still list them, so they can be switched back on.
     */
    private val _offCategories =
        MutableStateFlow(prefs.getStringSet(KEY_OFF_CATS, emptySet())!!.toSet())
    val offCategories: StateFlow<Set<String>> = _offCategories.asStateFlow()

    /** Switch raw categories ([categoryKey]s) off (hidden = true) or back on. Thread-safe. */
    @Synchronized
    fun setCategoriesOff(keys: Collection<String>, off: Boolean) {
        val next = if (off) _offCategories.value + keys else _offCategories.value - keys.toSet()
        if (next == _offCategories.value) return
        prefs.edit().putStringSet(KEY_OFF_CATS, next).apply()
        _offCategories.value = next
    }

    // ---- Hidden languages -------------------------------------------------------------------

    /**
     * Languages the user does not want to see: ISO 639-1 codes (`fr`) or script groups (`und-Cyrl`), as
     * produced by `LanguageDetector`. A standing rule applied when channels, movies and shows are read, so
     * it covers content synced later too. Nothing is stored on the items themselves.
     */
    private val _hiddenLanguages =
        MutableStateFlow(prefs.getStringSet(KEY_HIDDEN_LANGS, emptySet())!!.toSet())
    val hiddenLanguages: StateFlow<Set<String>> = _hiddenLanguages.asStateFlow()

    @Synchronized
    fun setLanguageHidden(language: String, hidden: Boolean) {
        val next = LanguageDetector.switched(_hiddenLanguages.value, language, hidden)
        if (next == _hiddenLanguages.value) return
        prefs.edit().putStringSet(KEY_HIDDEN_LANGS, next).apply()
        _hiddenLanguages.value = next
    }

    /** To be called whenever some of the [kind] were stored: what is there already can have another name since. */
    internal fun namesStored(kind: StreamKind) = synchronized(guideCache) {
        guideCache.edit().putLong("names_${kind.name}", namesVersion(kind) + 1).apply()
    }

    internal fun namesVersion(kind: StreamKind): Long = guideCache.getLong("names_${kind.name}", 0L)

    /**
     * The categories with nothing left in them while these languages are [hidden], as found the last time, if they were.
     * With [names], only if they were found among the very same ones.
     */
    internal fun emptiedCategories(kind: StreamKind, hidden: Set<String>, names: String? = null): Set<String>? =
        guideCache.getStringSet("emptied_${kind.name}", null)
            ?.takeIf { guideCache.getStringSet("emptied_${kind.name}_by", null) == hidden }
            ?.takeIf { names == null || guideCache.getString("emptied_${kind.name}_among", null) == names }?.toSet()

    internal fun setEmptiedCategories(kind: StreamKind, hidden: Set<String>, keys: Set<String>, names: String) {
        guideCache.edit().putStringSet("emptied_${kind.name}", keys).putStringSet("emptied_${kind.name}_by", hidden)
            .putString("emptied_${kind.name}_among", names).apply()
    }

    // ---- User category visibility and ordering (TV channels, shows, VOD) ---------------------

    /** User-hidden Live TV category group keys (independent of parental lock). */
    private val _userHiddenLiveCategories =
        MutableStateFlow(prefs.getStringSet(KEY_USER_HIDDEN_LIVE_CATS, emptySet())!!.toSet())
    val userHiddenLiveCategories: StateFlow<Set<String>> = _userHiddenLiveCategories.asStateFlow()

    /** Live TV custom category order (ordered list of group keys). */
    private val _liveCategoryOrder =
        MutableStateFlow(readStringList(KEY_LIVE_CAT_ORDER))
    val liveCategoryOrder: StateFlow<List<String>> = _liveCategoryOrder.asStateFlow()

    /** User-hidden Movie (VOD) category IDs/names. */
    private val _userHiddenMovieCategories =
        MutableStateFlow(prefs.getStringSet(KEY_USER_HIDDEN_MOVIE_CATS, emptySet())!!.toSet())
    val userHiddenMovieCategories: StateFlow<Set<String>> = _userHiddenMovieCategories.asStateFlow()

    /** Movie (VOD) custom category order (ordered list of category IDs/names). */
    private val _movieCategoryOrder =
        MutableStateFlow(readStringList(KEY_MOVIE_CAT_ORDER))
    val movieCategoryOrder: StateFlow<List<String>> = _movieCategoryOrder.asStateFlow()

    /** User-hidden Series (Shows) category IDs/names. */
    private val _userHiddenSeriesCategories =
        MutableStateFlow(prefs.getStringSet(KEY_USER_HIDDEN_SERIES_CATS, emptySet())!!.toSet())
    val userHiddenSeriesCategories: StateFlow<Set<String>> = _userHiddenSeriesCategories.asStateFlow()

    /** Series (Shows) custom category order (ordered list of category IDs/names). */
    private val _seriesCategoryOrder =
        MutableStateFlow(readStringList(KEY_SERIES_CAT_ORDER))
    val seriesCategoryOrder: StateFlow<List<String>> = _seriesCategoryOrder.asStateFlow()

    fun setUserHiddenLiveCategories(keys: Set<String>) {
        prefs.edit().putStringSet(KEY_USER_HIDDEN_LIVE_CATS, keys).apply()
        _userHiddenLiveCategories.value = keys.toSet()
    }

    fun setLiveCategoryOrder(keys: List<String>) {
        persistStringList(KEY_LIVE_CAT_ORDER, keys)
        _liveCategoryOrder.value = keys
    }

    fun setUserHiddenMovieCategories(keys: Set<String>) {
        prefs.edit().putStringSet(KEY_USER_HIDDEN_MOVIE_CATS, keys).apply()
        _userHiddenMovieCategories.value = keys.toSet()
    }

    fun setMovieCategoryOrder(keys: List<String>) {
        persistStringList(KEY_MOVIE_CAT_ORDER, keys)
        _movieCategoryOrder.value = keys
    }

    fun setUserHiddenSeriesCategories(keys: Set<String>) {
        prefs.edit().putStringSet(KEY_USER_HIDDEN_SERIES_CATS, keys).apply()
        _userHiddenSeriesCategories.value = keys.toSet()
    }

    fun setSeriesCategoryOrder(keys: List<String>) {
        persistStringList(KEY_SERIES_CAT_ORDER, keys)
        _seriesCategoryOrder.value = keys
    }

    fun isCategoryHidden(kind: StreamKind, key: String): Boolean = when (kind) {
        StreamKind.LIVE -> key in _userHiddenLiveCategories.value
        StreamKind.MOVIE -> key in _userHiddenMovieCategories.value
        StreamKind.SERIES -> key in _userHiddenSeriesCategories.value
    }

    fun toggleCategoryHidden(kind: StreamKind, key: String) {
        when (kind) {
            StreamKind.LIVE -> {
                val current = _userHiddenLiveCategories.value.toMutableSet()
                if (key in current) current.remove(key) else current.add(key)
                setUserHiddenLiveCategories(current)
            }
            StreamKind.MOVIE -> {
                val current = _userHiddenMovieCategories.value.toMutableSet()
                if (key in current) current.remove(key) else current.add(key)
                setUserHiddenMovieCategories(current)
            }
            StreamKind.SERIES -> {
                val current = _userHiddenSeriesCategories.value.toMutableSet()
                if (key in current) current.remove(key) else current.add(key)
                setUserHiddenSeriesCategories(current)
            }
        }
    }

    fun resetCategoryOrder(kind: StreamKind) {
        when (kind) {
            StreamKind.LIVE -> setLiveCategoryOrder(emptyList())
            StreamKind.MOVIE -> setMovieCategoryOrder(emptyList())
            StreamKind.SERIES -> setSeriesCategoryOrder(emptyList())
        }
    }

    fun showAllCategories(kind: StreamKind) {
        when (kind) {
            StreamKind.LIVE -> setUserHiddenLiveCategories(emptySet())
            StreamKind.MOVIE -> setUserHiddenMovieCategories(emptySet())
            StreamKind.SERIES -> setUserHiddenSeriesCategories(emptySet())
        }
    }

    fun showCategories(kind: StreamKind, keys: Set<String>) {
        if (keys.isEmpty()) return
        when (kind) {
            StreamKind.LIVE -> setUserHiddenLiveCategories(_userHiddenLiveCategories.value - keys)
            StreamKind.MOVIE -> setUserHiddenMovieCategories(_userHiddenMovieCategories.value - keys)
            StreamKind.SERIES -> setUserHiddenSeriesCategories(_userHiddenSeriesCategories.value - keys)
        }
    }

    fun hideAllCategories(kind: StreamKind, allKeys: Set<String>) {
        when (kind) {
            StreamKind.LIVE -> setUserHiddenLiveCategories(allKeys)
            StreamKind.MOVIE -> setUserHiddenMovieCategories(allKeys)
            StreamKind.SERIES -> setUserHiddenSeriesCategories(allKeys)
        }
    }

    fun hideCategories(kind: StreamKind, keys: Set<String>) {
        if (keys.isEmpty()) return
        when (kind) {
            StreamKind.LIVE -> setUserHiddenLiveCategories(_userHiddenLiveCategories.value + keys)
            StreamKind.MOVIE -> setUserHiddenMovieCategories(_userHiddenMovieCategories.value + keys)
            StreamKind.SERIES -> setUserHiddenSeriesCategories(_userHiddenSeriesCategories.value + keys)
        }
    }

    private fun hashPin(pin: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("opentv-pin::$pin".toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
        _themeMode.value = mode
    }

    fun setChannelLayout(layout: ChannelLayout) {
        prefs.edit().putString(KEY_CHANNEL_LAYOUT, layout.name).apply()
        _channelLayout.value = layout
    }

    fun setGuidePreviewMode(mode: GuidePreviewMode) {
        prefs.edit().putString(KEY_PREVIEW_MODE, mode.name).apply()
        _guidePreviewMode.value = mode
    }

    fun setPlaylistMode(mode: PlaylistMode) {
        prefs.edit().putString(KEY_PLAYLIST_MODE, mode.name).apply()
        _playlistMode.value = mode
    }

    fun setSubtitlesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SUBTITLES, enabled).apply()
        _subtitlesEnabled.value = enabled
    }

    fun setGuidePreviewVideo(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREVIEW_VIDEO, enabled).apply()
        _guidePreviewVideo.value = enabled
        _guideVideo.value = guideHasVideo()
    }

    fun setLiteMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LITE_MODE, enabled).apply()
        _liteMode.value = enabled
        _guideVideo.value = guideHasVideo()
        liteModeUntold = false
    }

    /** Whether the viewer has yet to be told why their guide has lost its moving picture. */
    var liteModeUntold: Boolean
        get() = prefs.getBoolean(KEY_LITE_MODE_UNTOLD, false)
        set(value) = prefs.edit().putBoolean(KEY_LITE_MODE_UNTOLD, value).apply()

    fun setGuidePreviewSound(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PREVIEW_SOUND, enabled).apply()
        _guidePreviewSound.value = enabled
    }

    fun setGuideIndicators(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GUIDE_INDICATORS, enabled).apply()
        _guideIndicators.value = enabled
    }

    fun setGuideDescriptionFirst(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GUIDE_DESCRIPTION_FIRST, enabled).apply()
        _guideDescriptionFirst.value = enabled
    }

    fun setGuideAppearance(value: GuideAppearance) {
        val choice = if (value.hours in 2..4) value else value.copy(hours = 0)
        prefs.edit()
            .putInt(KEY_GUIDE_HOURS, choice.hours)
            .putBoolean(KEY_GUIDE_LOGOS, choice.logos)
            .putBoolean(KEY_GUIDE_TWO_LINES, choice.twoLines)
            .putBoolean(KEY_GUIDE_HIGHLIGHT, choice.highlight)
            .putBoolean(KEY_GUIDE_TIME_LINE, choice.timeLine)
            .putBoolean(KEY_GUIDE_WRAP_NAMES, choice.wrapNames)
            .putBoolean(KEY_GUIDE_OUTLINE, choice.outline)
            .apply()
        _guideAppearance.value = choice
    }

    fun setCompactGuide(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_COMPACT_GUIDE, enabled).apply()
        _compactGuide.value = enabled
    }

    fun setChannelNumbers(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHANNEL_NUMBERS, enabled).apply()
        _channelNumbers.value = enabled
    }

    fun setGuideGoesRound(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GUIDE_GOES_ROUND, enabled).apply()
        _guideGoesRound.value = enabled
    }

    /** Whether launching the app jumps straight back to the last channel you watched. */
    private val _resumeLastChannel = MutableStateFlow(prefs.getBoolean(KEY_RESUME_LAST, false))
    val resumeLastChannel: StateFlow<Boolean> = _resumeLastChannel.asStateFlow()

    fun setResumeLastChannel(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RESUME_LAST, enabled).apply()
        _resumeLastChannel.value = enabled
    }

    /** Whether Live TV opens on Favourites (when there are any) rather than the first category. */
    private val _startOnFavourites = MutableStateFlow(prefs.getBoolean(KEY_START_ON_FAVOURITES, false))
    val startOnFavourites: StateFlow<Boolean> = _startOnFavourites.asStateFlow()

    fun setStartOnFavourites(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_START_ON_FAVOURITES, enabled).apply()
        _startOnFavourites.value = enabled
    }

    /**
     * The user's own order for favourite channels, as channel ids. Favourites not listed here
     * (newly starred ones) follow in the provider's order.
     */
    private val _favouriteOrder =
        MutableStateFlow(readStringList(KEY_FAVOURITE_ORDER).mapNotNull { it.toLongOrNull() })
    val favouriteOrder: StateFlow<List<Long>> = _favouriteOrder.asStateFlow()

    fun setFavouriteOrder(ids: List<Long>) {
        persistStringList(KEY_FAVOURITE_ORDER, ids.map { it.toString() })
        _favouriteOrder.value = ids
    }

    /**
     * Whether some favourites can be here twice, to be put right when the app starts. Up to 0.16.2 it made
     * two of one, here or on the device that a backup is from (#155).
     */
    var favouritesMayBeDoubled: Boolean
        get() = prefs.getBoolean(KEY_FAVOURITES_DOUBLED, true)
        set(value) { prefs.edit().putBoolean(KEY_FAVOURITES_DOUBLED, value).apply() }

    /** The providers that are only off because the backup they are from had no login for them, as their ids. */
    var providersWithoutLogin: Set<Long>
        get() = prefs.getStringSet(KEY_WITHOUT_LOGIN, emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()
        set(ids) { prefs.edit().putStringSet(KEY_WITHOUT_LOGIN, ids.map { it.toString() }.toSet()).apply() }

    /** Whether picking a live channel hands it to an external player instead of OpenTV's own. */
    private val _externalPlayerDefault = MutableStateFlow(prefs.getBoolean(KEY_EXTERNAL_PLAYER, false))
    val externalPlayerDefault: StateFlow<Boolean> = _externalPlayerDefault.asStateFlow()

    fun setExternalPlayerDefault(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_EXTERNAL_PLAYER, enabled).apply()
        _externalPlayerDefault.value = enabled
    }

    /** Whether remote channel up/down keys are reversed (CH+ down, CH- up). */
    private val _invertChannelKeys = MutableStateFlow(prefs.getBoolean(KEY_INVERT_CHANNELS, false))
    val invertChannelKeys: StateFlow<Boolean> = _invertChannelKeys.asStateFlow()

    fun setInvertChannelKeys(inverted: Boolean) {
        prefs.edit().putBoolean(KEY_INVERT_CHANNELS, inverted).apply()
        _invertChannelKeys.value = inverted
    }

    /** What the remote buttons do in the full-screen live player. */
    private val _playerButtons = MutableStateFlow(
        PlayerButton.entries.associateWith { it.actionFromStoredValue(prefs.getString(it.storageKey, null)) },
    )
    val playerButtons: StateFlow<Map<PlayerButton, PlayerAction>> = _playerButtons.asStateFlow()

    private val _playerHolds = MutableStateFlow(
        PlayerButton.entries.mapNotNull { button ->
            val saved = prefs.getString(button.holdKey, null)
            PlayerAction.entries.find { it.name == saved }?.let { button to it }
        }.toMap(),
    )
    val playerHolds: StateFlow<Map<PlayerButton, PlayerAction>> = _playerHolds.asStateFlow()

    fun setPlayerHold(button: PlayerButton, action: PlayerAction?) {
        prefs.edit().putString(button.holdKey, action?.name).apply()
        _playerHolds.value = if (action == null) _playerHolds.value - button else _playerHolds.value + (button to action)
    }

    fun setPlayerButton(button: PlayerButton, action: PlayerAction) {
        if (button == PlayerButton.OK) return
        prefs.edit().putString(button.storageKey, action.name).apply()
        _playerButtons.value = _playerButtons.value + (button to action)
    }

    fun resetPlayerButtons() {
        val edit = prefs.edit()
        PlayerButton.entries.forEach { edit.remove(it.storageKey).remove(it.holdKey) }
        edit.apply()
        _playerButtons.value = PlayerButton.entries.associateWith { it.defaultAction }
        _playerHolds.value = emptyMap()
    }

    /**
     * A one-shot bookmark: "open on the channel I was on next time".
     *
     * Set by the player's **Turn off** button, whose whole meaning is "I am leaving, and this
     * is where I was" — the gesture of a television set being switched off and found again
     * later on the same channel. It is deliberately not the standing "resume last channel"
     * preference: that one is a decision about how the app always opens, and this is a
     * decision about this one evening. It is consumed by the next launch.
     */
    var resumeOnNextLaunch: Boolean
        get() = prefs.getBoolean(KEY_RESUME_NEXT, false)
        set(value) { prefs.edit().putBoolean(KEY_RESUME_NEXT, value).apply() }

    /** Whether the notification permission has been asked for on the radio's account: once is enough. */
    var radioNotificationAsked: Boolean
        get() = prefs.getBoolean(KEY_RADIO_NOTIFICATION_ASKED, false)
        set(value) { prefs.edit().putBoolean(KEY_RADIO_NOTIFICATION_ASKED, value).apply() }

    /**
     * Which guide was last looked through for sport, and until when it has any (0 for none). With it the
     * Sports entry is there from the start, and a guide that hasn't changed isn't read again to tell.
     */
    var sportsGuideMark: String
        get() = prefs.getString(KEY_SPORTS_MARK, null).orEmpty()
        set(value) { prefs.edit().putString(KEY_SPORTS_MARK, value).apply() }

    var sportsUntilMillis: Long
        get() = prefs.getLong(KEY_SPORTS_UNTIL, 0)
        set(value) { prefs.edit().putLong(KEY_SPORTS_UNTIL, value).apply() }

    private val _liveToolbar = MutableStateFlow(LiveToolbarOrder.decode(prefs.getString(KEY_LIVE_TOOLBAR, null)))
    val liveToolbar = _liveToolbar.asStateFlow()

    fun setLiveToolbar(layout: LiveToolbarOrder) {
        prefs.edit().putString(KEY_LIVE_TOOLBAR, layout.encode()).apply()
        _liveToolbar.value = layout
    }

    // ---- Zapping, preview timing, start-up --------------------------------------------------

    /**
     * How long a channel change waits for the next press before it actually tunes, in ms.
     *
     * Every press inside the window is folded into one tune, so a short delay feels snappier on a
     * fast line and a longer one stops a slow box opening (and abandoning) a stream per channel
     * when the viewer holds CH+. The banner always changes at once; only the tune waits.
     */
    private val _zapDelayMillis = MutableStateFlow(prefs.getInt(KEY_ZAP_DELAY, DEFAULT_ZAP_DELAY_MILLIS))
    val zapDelayMillis: StateFlow<Int> = _zapDelayMillis.asStateFlow()

    fun setZapDelayMillis(millis: Int) {
        val value = millis.coerceIn(0, MAX_DELAY_MILLIS)
        prefs.edit().putInt(KEY_ZAP_DELAY, value).apply()
        _zapDelayMillis.value = value
    }

    /** Going on to another copy, or to the next channel, by itself when one doesn't start. */
    private val _skipsDeadChannels = MutableStateFlow(prefs.getBoolean(KEY_SKIP_DEAD_CHANNELS, false))
    val skipsDeadChannels: StateFlow<Boolean> = _skipsDeadChannels.asStateFlow()

    fun setSkipsDeadChannels(skips: Boolean) {
        prefs.edit().putBoolean(KEY_SKIP_DEAD_CHANNELS, skips).apply()
        _skipsDeadChannels.value = skips
    }

    /** Whether OpenTV speaks up by itself when there is a new version. The important ones are announced either way. */
    private val _tellsOfUpdates = MutableStateFlow(prefs.getBoolean(KEY_TELL_OF_UPDATES, true))
    val tellsOfUpdates: StateFlow<Boolean> = _tellsOfUpdates.asStateFlow()

    fun setTellsOfUpdates(tells: Boolean) {
        prefs.edit().putBoolean(KEY_TELL_OF_UPDATES, tells).apply()
        _tellsOfUpdates.value = tells
    }

    /** How long the highlight has to rest on a channel before the guide's preview tunes to it. */
    private val _previewDelayMillis =
        MutableStateFlow(prefs.getInt(KEY_PREVIEW_DELAY, DEFAULT_PREVIEW_DELAY_MILLIS))
    val previewDelayMillis: StateFlow<Int> = _previewDelayMillis.asStateFlow()

    fun setPreviewDelayMillis(millis: Int) {
        val value = millis.coerceIn(0, MAX_DELAY_MILLIS)
        prefs.edit().putInt(KEY_PREVIEW_DELAY, value).apply()
        _previewDelayMillis.value = value
    }

    /**
     * Open OpenTV when the television finishes starting up. Off by default: taking over the home
     * screen is something a viewer opts into, never something an app decides for them.
     */
    private val _startOnBoot = MutableStateFlow(prefs.getBoolean(KEY_START_ON_BOOT, false))
    val startOnBoot: StateFlow<Boolean> = _startOnBoot.asStateFlow()

    fun setStartOnBoot(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_START_ON_BOOT, enabled).apply()
        _startOnBoot.value = enabled
    }

    // ---- Reminders ---------------------------------------------------------------------------

    /** Minutes before a programme starts that its reminder goes off. 0 rings at the start. */
    private val _reminderLeadMinutes = MutableStateFlow(prefs.getInt(KEY_REMINDER_LEAD, 0))
    val reminderLeadMinutes: StateFlow<Int> = _reminderLeadMinutes.asStateFlow()

    fun setReminderLeadMinutes(minutes: Int) {
        val value = minutes.coerceIn(0, MAX_REMINDER_LEAD_MINUTES)
        prefs.edit().putInt(KEY_REMINDER_LEAD, value).apply()
        _reminderLeadMinutes.value = value
    }

    // ---- Guide refresh and corrections -------------------------------------------------------

    /**
     * How often the guide (and the catalogue with it) refreshes in the background, in hours.
     * Six suits most providers; a provider that rewrites its guide through the day wants less, and
     * a slow box on a big guide wants more.
     */
    private val _epgRefreshHours =
        MutableStateFlow(prefs.getInt(KEY_EPG_REFRESH_HOURS, DEFAULT_EPG_REFRESH_HOURS))
    val epgRefreshHours: StateFlow<Int> = _epgRefreshHours.asStateFlow()

    fun setEpgRefreshHours(hours: Int) {
        val value = hours.coerceIn(1, 48)
        prefs.edit().putInt(KEY_EPG_REFRESH_HOURS, value).apply()
        _epgRefreshHours.value = value
    }

    /**
     * Per-guide-channel time corrections, in minutes, keyed by the guide channel id.
     *
     * Keyed by the guide channel rather than the provider channel on purpose: a guide that is an
     * hour out is wrong for every channel fed from it, and keying by the guide keeps the shift
     * attached when a resync renumbers the provider's channels. See [app.opentv.data.repo.EpgOffsets].
     */
    private val _epgOffsets = MutableStateFlow(readEpgOffsets())
    val epgOffsets: StateFlow<Map<String, Int>> = _epgOffsets.asStateFlow()

    @Synchronized
    fun setEpgOffset(epgChannelId: String, minutes: Int) {
        val clamped = minutes.coerceIn(-MAX_EPG_OFFSET_MINUTES, MAX_EPG_OFFSET_MINUTES)
        val next = if (clamped == 0) _epgOffsets.value - epgChannelId
        else _epgOffsets.value + (epgChannelId to clamped)
        if (next == _epgOffsets.value) return
        prefs.edit().putString(KEY_EPG_OFFSETS, addonJson.encodeToString(next)).apply()
        _epgOffsets.value = next
    }

    private fun readEpgOffsets(): Map<String, Int> =
        runCatching {
            prefs.getString(KEY_EPG_OFFSETS, null)?.let { addonJson.decodeFromString<Map<String, Int>>(it) }
        }.getOrNull().orEmpty()

    // ---- Backup ------------------------------------------------------------------------------

    /** Every stored preference, raw, for a backup file. See [app.opentv.backup.BackupPrefs]. */
    fun rawPreferences(): Map<String, Any?> = prefs.all.toMap()

    /**
     * Writes restored preferences in one go. The flows above were read when this object was made,
     * so a restore is followed by a restart rather than trying to re-read forty of them by hand.
     */
    fun writeRawPreferences(values: Map<String, Any?>): Boolean {
        val edit = prefs.edit()
        for ((key, value) in values) {
            when (value) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        return edit.commit()
    }

    // ---- Recording behaviour -----------------------------------------------------------------

    /**
     * The whole recording feature, on or off. On by default, which is how the app has always
     * behaved. Off is for people who never record and would rather not see a Record button on
     * every menu: the buttons, the Recordings list and the switch-over banner go, and no alarm is
     * set. Nothing is deleted — finished recordings stay where they are and bookings wait, unfired,
     * until this is switched back on.
     */
    private val _recordingEnabled = MutableStateFlow(prefs.getBoolean(KEY_REC_ENABLED, true))
    val recordingEnabled: StateFlow<Boolean> = _recordingEnabled.asStateFlow()

    fun setRecordingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_REC_ENABLED, enabled).apply()
        _recordingEnabled.value = enabled
    }

    /** Minutes to start a scheduled recording early, so a late start isn't clipped. */
    private val _recordPadStartMinutes = MutableStateFlow(prefs.getInt(KEY_PAD_START, 1))
    val recordPadStartMinutes: StateFlow<Int> = _recordPadStartMinutes.asStateFlow()

    /** Minutes to keep recording past the listed end, so an overrun (sport/news) isn't cut off. */
    private val _recordPadEndMinutes = MutableStateFlow(prefs.getInt(KEY_PAD_END, 5))
    val recordPadEndMinutes: StateFlow<Int> = _recordPadEndMinutes.asStateFlow()

    fun setRecordPadding(startMinutes: Int, endMinutes: Int) {
        val s = startMinutes.coerceIn(0, 30)
        val e = endMinutes.coerceIn(0, 60)
        prefs.edit().putInt(KEY_PAD_START, s).putInt(KEY_PAD_END, e).apply()
        _recordPadStartMinutes.value = s
        _recordPadEndMinutes.value = e
    }

    /**
     * When a scheduled recording starts, switch the box to it (playing from the growing file, so no
     * extra provider connection). Essential on a single-connection provider, where recording one
     * channel while another plays gets one of them cut. Default on.
     */
    private val _recordAutoSwitch = MutableStateFlow(prefs.getBoolean(KEY_REC_AUTOSWITCH, true))
    val recordAutoSwitch: StateFlow<Boolean> = _recordAutoSwitch.asStateFlow()

    fun setRecordAutoSwitch(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_REC_AUTOSWITCH, enabled).apply()
        _recordAutoSwitch.value = enabled
    }

    /**
     * Pause & rewind live TV: the player keeps the last couple of minutes of the current
     * channel in memory, so a paused picture can be scrubbed back. Experimental, and it costs
     * memory on a weak box, so it is opt-in (off by default); when off, playback is unchanged.
     *
     * This is the *client-side* window — a couple of minutes, and only for streams the
     * player can seek in. The provider's own archive, days of past programmes, is the
     * catch-up feature, and it works whatever this is set to.
     */
    private val _livePauseEnabled = MutableStateFlow(prefs.getBoolean(KEY_LIVE_PAUSE, false))
    val livePauseEnabled: StateFlow<Boolean> = _livePauseEnabled.asStateFlow()

    fun setLivePauseEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LIVE_PAUSE, enabled).apply()
        _livePauseEnabled.value = enabled
    }

    /**
     * How far back live TV can be rewound once it has been paused, in minutes. A stream with its
     * own rewind window uses that instead; any other is buffered to this device's cache, capped by
     * this and by a share of the free space, whichever is smaller.
     */
    private val _timeshiftMinutes = MutableStateFlow(
        prefs.getInt(KEY_TIMESHIFT_MINUTES, DEFAULT_TIMESHIFT_MINUTES)
            .coerceIn(MIN_TIMESHIFT_MINUTES, MAX_TIMESHIFT_MINUTES),
    )
    val timeshiftMinutes: StateFlow<Int> = _timeshiftMinutes.asStateFlow()

    fun setTimeshiftMinutes(minutes: Int) {
        val value = minutes.coerceIn(MIN_TIMESHIFT_MINUTES, MAX_TIMESHIFT_MINUTES)
        prefs.edit().putInt(KEY_TIMESHIFT_MINUTES, value).apply()
        _timeshiftMinutes.value = value
    }

    /**
     * Switch the television to the programme's frame rate (24, 25, 50…) while it plays, the way a
     * Blu-ray player does, so motion doesn't judder. Off by default: on many TVs the switch blanks
     * the screen for a second or two, which a viewer should choose rather than discover.
     */
    private val _autoFrameRate = MutableStateFlow(prefs.getBoolean(KEY_AUTO_FRAME_RATE, false))
    val autoFrameRate: StateFlow<Boolean> = _autoFrameRate.asStateFlow()

    fun setAutoFrameRate(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_FRAME_RATE, enabled).apply()
        _autoFrameRate.value = enabled
    }

    /**
     * How much later the sound plays than the picture, in milliseconds; below zero is sooner.
     *
     * One value for everything on this device: what it makes up for is a soundbar, a Bluetooth
     * speaker or a television's own processing, which put every channel out by the same amount.
     */
    private val _audioDelayMillis = MutableStateFlow(prefs.getInt(KEY_AUDIO_DELAY, 0))
    val audioDelayMillis: StateFlow<Int> = _audioDelayMillis.asStateFlow()

    fun setAudioDelayMillis(millis: Int) {
        prefs.edit().putInt(KEY_AUDIO_DELAY, millis).apply()
        _audioDelayMillis.value = millis
    }

    /** How subtitles are drawn: the device's own caption style, or the viewer's here. */
    private val _subtitleLook = MutableStateFlow(SubtitleLook.decoded(prefs.getString(KEY_SUBTITLE_LOOK, null)))
    val subtitleLook: StateFlow<SubtitleLook> = _subtitleLook.asStateFlow()

    fun setSubtitleLook(look: SubtitleLook) {
        prefs.edit().putString(KEY_SUBTITLE_LOOK, look.encoded()).apply()
        _subtitleLook.value = look
    }

    /**
     * The language to look for subtitles in, in OpenSubtitles' own code (see
     * [app.opentv.subtitles.SubtitleLanguages]). Blank for the one the app is in.
     */
    private val _subtitleLanguage = MutableStateFlow(prefs.getString(KEY_SUBTITLE_LANGUAGE, "").orEmpty())
    val subtitleLanguage: StateFlow<String> = _subtitleLanguage.asStateFlow()

    fun setSubtitleLanguage(code: String) {
        prefs.edit().putString(KEY_SUBTITLE_LANGUAGE, code).apply()
        _subtitleLanguage.value = code
    }

    /**
     * Look for subtitles online when a film or episode comes without any. Off until asked for, like
     * [skipLookup]: it tells someone else what is being watched.
     */
    private val _subtitlesByItself = MutableStateFlow(prefs.getBoolean(KEY_AUTO_SUBTITLES, false))
    val subtitlesByItself: StateFlow<Boolean> = _subtitlesByItself.asStateFlow()

    fun setSubtitlesByItself(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SUBTITLES, enabled).apply()
        _subtitlesByItself.value = enabled
    }

    /** Rather have subtitles that describe sounds as well, for somebody who can't hear them. */
    private val _subtitlesForHardOfHearing = MutableStateFlow(prefs.getBoolean(KEY_SUBTITLES_HARD_OF_HEARING, false))
    val subtitlesForHardOfHearing: StateFlow<Boolean> = _subtitlesForHardOfHearing.asStateFlow()

    fun setSubtitlesForHardOfHearing(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SUBTITLES_HARD_OF_HEARING, enabled).apply()
        _subtitlesForHardOfHearing.value = enabled
    }

    enum class VodClock { OFF, TOP_LEFT, TOP_RIGHT }

    private val _vodClock = MutableStateFlow(
        VodClock.entries.firstOrNull { it.name == prefs.getString(KEY_VOD_CLOCK, null) } ?: VodClock.OFF,
    )
    val vodClock: StateFlow<VodClock> = _vodClock.asStateFlow()

    fun setVodClock(position: VodClock) {
        prefs.edit().putString(KEY_VOD_CLOCK, position.name).apply()
        _vodClock.value = position
    }

    /** What to do when an episode reaches its recap or intro. */
    enum class SkipMode { ASK, AUTOMATIC, OFF }

    private val _skipMode = MutableStateFlow(
        SkipMode.entries.firstOrNull { it.name == prefs.getString(KEY_SKIP_MODE, null) } ?: SkipMode.ASK,
    )
    val skipMode: StateFlow<SkipMode> = _skipMode.asStateFlow()

    fun setSkipMode(mode: SkipMode) {
        prefs.edit().putString(KEY_SKIP_MODE, mode.name).apply()
        _skipMode.value = mode
    }

    /**
     * Ask an online database where intros are. Off until asked for: every question tells someone
     * else what is being watched. Set through [app.opentv.data.repo.SkipRepository.setLookup].
     */
    private val _skipLookup = MutableStateFlow(prefs.getBoolean(KEY_SKIP_LOOKUP, false))
    val skipLookup: StateFlow<Boolean> = _skipLookup.asStateFlow()

    fun setSkipLookup(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SKIP_LOOKUP, enabled).apply()
        _skipLookup.value = enabled
    }

    /** Whether a phone has already been told what more than two multiview tiles cost. */
    val multiviewPhoneNoticeSeen: Boolean get() = prefs.getBoolean(KEY_MV_PHONE_NOTICE, false)

    fun markMultiviewPhoneNoticeSeen() {
        prefs.edit().putBoolean(KEY_MV_PHONE_NOTICE, true).apply()
    }

    // ---- Content types -----------------------------------------------------------------------

    /**
     * Which sections (Live TV, Movies, Shows) are shown. A section switched off loses its tab,
     * drops out of Search and My Views, and is skipped when syncing (see [ContentSections]).
     * Already-synced rows are left in place, so switching it back on shows them straight away
     * while a fresh sync runs. The last section that is on can't be switched off.
     */
    private val initialSections = ContentSections.normalised(
        ContentSections.State(
            live = prefs.getBoolean(KEY_CONTENT_LIVE, true),
            movies = prefs.getBoolean(KEY_CONTENT_MOVIES, true),
            series = prefs.getBoolean(KEY_CONTENT_SERIES, true),
        ),
    )

    private val _liveEnabled = MutableStateFlow(initialSections.live)
    val liveEnabled: StateFlow<Boolean> = _liveEnabled.asStateFlow()

    private val _moviesEnabled = MutableStateFlow(initialSections.movies)
    val moviesEnabled: StateFlow<Boolean> = _moviesEnabled.asStateFlow()

    private val _seriesEnabled = MutableStateFlow(initialSections.series)
    val seriesEnabled: StateFlow<Boolean> = _seriesEnabled.asStateFlow()

    /** The three section switches as they stand now. */
    fun contentSections(): ContentSections.State =
        ContentSections.State(_liveEnabled.value, _moviesEnabled.value, _seriesEnabled.value)

    /**
     * Switch a section on or off. Returns false, changing nothing, when asked to switch off the
     * last section still on.
     */
    fun setSectionEnabled(section: ContentSection, enabled: Boolean): Boolean {
        if (!enabled && !ContentSections.canTurnOff(section, contentSections())) return false
        when (section) {
            ContentSection.LIVE -> {
                prefs.edit().putBoolean(KEY_CONTENT_LIVE, enabled).apply()
                _liveEnabled.value = enabled
            }
            // Also reset the VOD freshness stamp so the next Movies/Shows open re-syncs immediately
            // rather than waiting out the cache TTL — turning a section on should show it now.
            ContentSection.MOVIES -> {
                prefs.edit().putBoolean(KEY_CONTENT_MOVIES, enabled).clearVodSyncStamps().apply()
                _moviesEnabled.value = enabled
            }
            ContentSection.SERIES -> {
                prefs.edit().putBoolean(KEY_CONTENT_SERIES, enabled).clearVodSyncStamps().apply()
                _seriesEnabled.value = enabled
            }
        }
        return true
    }

    fun setLiveEnabled(enabled: Boolean): Boolean = setSectionEnabled(ContentSection.LIVE, enabled)

    fun setMoviesEnabled(enabled: Boolean): Boolean = setSectionEnabled(ContentSection.MOVIES, enabled)

    fun setSeriesEnabled(enabled: Boolean): Boolean = setSectionEnabled(ContentSection.SERIES, enabled)

    /**
     * UI language override. Blank = follow the device; otherwise a BCP-47 tag ("en", "es").
     * Applied at [android.content.ContextWrapper.attachBaseContext] time so the whole app —
     * including notifications built off the app context — picks it up.
     */
    private val _languageTag = MutableStateFlow(prefs.getString(KEY_LANGUAGE, "").orEmpty())
    val languageTag: StateFlow<String> = _languageTag.asStateFlow()

    fun setLanguageTag(tag: String) {
        prefs.edit().putString(KEY_LANGUAGE, tag).apply()
        _languageTag.value = tag
    }

    /** The last channel played, for boot-to-last-channel. Not a flow — only read once at launch. */
    var lastChannelId: Long
        get() = prefs.getLong(KEY_LAST_CHANNEL, 0L)
        set(value) = noteLastChannel(value, chosen = value)

    /**
     * The entry of the channel list that [lastChannelId] was chosen by. They differ once another copy of the channel
     * has stepped in, maybe out of another category. The guide goes by this one, to stay on the category the viewer
     * was in (issue #306).
     */
    var lastChosenId: Long
        get() = prefs.getLong(KEY_LAST_CHOSEN, 0L).takeIf { it > 0L } ?: lastChannelId
        set(value) { prefs.edit().putLong(KEY_LAST_CHOSEN, value).apply() }

    /** [id] is on, after the viewer has chosen [chosen]. */
    fun noteLastChannel(id: Long, chosen: Long) {
        // The same one again is no new choice: Back in the guide puts it on once more, and so may the next start.
        val entry = if (chosen > 0L && chosen == lastChannelId) lastChosenId else chosen
        prefs.edit().putLong(KEY_LAST_CHANNEL, id).putLong(KEY_LAST_CHOSEN, entry).apply()
    }

    /**
     * Video scaling in the player, as an [androidx.media3.ui.AspectRatioFrameLayout] RESIZE_MODE_*
     * constant (0 = Fit). Persisted so the choice survives leaving the player, which testers asked
     * for — picking Fill every single time you open a channel gets old fast.
     */
    private val _playerResizeMode = MutableStateFlow(prefs.getInt(KEY_RESIZE_MODE, 0))
    val playerResizeMode: StateFlow<Int> = _playerResizeMode.asStateFlow()

    fun setPlayerResizeMode(mode: Int) {
        prefs.edit().putInt(KEY_RESIZE_MODE, mode).apply()
        _playerResizeMode.value = mode
    }

    /**
     * How much guide to keep.
     *
     * A ceiling, not a promise: a provider only serves what its own archive holds, and the
     * panel is asked for the same number of days. Keeping more means a bigger database and
     * a longer guide download, so the choice belongs to whoever pays for the box's memory.
     */
    enum class GuideHistory(val days: Int) {
        ONE_DAY(1),
        THREE_DAYS(3),
        SEVEN_DAYS(7);

        companion object {
            fun fromStoredValue(value: String?): GuideHistory =
                entries.firstOrNull { it.name == value } ?: ONE_DAY
        }
    }

    private val _guideHistory = MutableStateFlow(savedGuideHistory(context))
    val guideHistory: StateFlow<GuideHistory> = _guideHistory.asStateFlow()

    fun setGuideHistory(history: GuideHistory) {
        prefs.edit().putString(KEY_GUIDE_HISTORY, history.name).apply()
        _guideHistory.value = history
    }

    private fun readThemeMode(): ThemeMode =
        runCatching { ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: "") }
            .getOrDefault(ThemeMode.SYSTEM)

    private fun readColorTheme(): ColorTheme =
        runCatching { ColorTheme.valueOf(prefs.getString(KEY_COLOR_THEME, null) ?: "") }
            .getOrDefault(ColorTheme.BLUE)

    /** The saved percentage, or what the old four-option setting stood for if that is all there is. */
    private fun readUiScalePercent(): Int =
        if (prefs.contains(KEY_UI_SCALE_PERCENT)) {
            SizePercent.clamp(prefs.getInt(KEY_UI_SCALE_PERCENT, SizePercent.DEFAULT))
        } else {
            SizePercent.fromLegacyScale(prefs.getString(KEY_UI_SCALE, null)) ?: SizePercent.DEFAULT
        }

    /**
     * The saved mode, or the device's own opinion while the user has not chosen one.
     *
     * A stored value that is not a mode we know (an older build, a hand-edited prefs file)
     * falls back to detection rather than throwing the app into an unknown state.
     */
    private fun readAppMode(context: Context): AppMode =
        runCatching { AppMode.valueOf(prefs.getString(KEY_APP_MODE, null) ?: "") }
            .getOrElse { if (context.isTelevisionDevice()) AppMode.TV else AppMode.PHONE }

    /**
     * A device that is short of memory is in Lite mode from the first start on, unless its viewer had asked
     * for the moving picture before there was one. That is settled once: a backup from another device may
     * bring along what was asked for there.
     */
    private fun readLiteMode(context: Context): Boolean {
        if (prefs.contains(KEY_LITE_MODE)) return prefs.getBoolean(KEY_LITE_MODE, false)
        val lite = DeviceMemory.isShort(context) && !prefs.getBoolean(KEY_PREVIEW_VIDEO, false)
        prefs.edit()
            .putBoolean(KEY_LITE_MODE, lite)
            // Whoever is new to the app has lost nothing.
            .putBoolean(KEY_LITE_MODE_UNTOLD, lite && _guidePreviewVideo.value && context.hasBeenUpdated())
            .apply()
        return lite
    }

    private fun readChannelLayout(): ChannelLayout =
        runCatching { ChannelLayout.valueOf(prefs.getString(KEY_CHANNEL_LAYOUT, null) ?: "") }
            .getOrDefault(ChannelLayout.GRID)

    private fun readGuidePreviewMode(): GuidePreviewMode =
        runCatching { GuidePreviewMode.valueOf(prefs.getString(KEY_PREVIEW_MODE, null) ?: "") }
            .getOrDefault(GuidePreviewMode.CURRENT_CHANNEL)

    private fun readPlaylistMode(): PlaylistMode =
        runCatching { PlaylistMode.valueOf(prefs.getString(KEY_PLAYLIST_MODE, null) ?: "") }
            .getOrDefault(PlaylistMode.MERGED)

    // ---- Recording ---------------------------------------------------------------------------

    /**
     * Where recordings are written: this box's internal storage, a NAS over SMB or NFS, or a plugged-in
     * USB / external drive addressed through the Storage Access Framework (a granted tree URI —
     * the only way to write removable storage on modern Android without a raw filesystem path).
     */
    enum class RecordingTarget { INTERNAL, SMB, USB, NFS }

    private val _recordingTarget = MutableStateFlow(readRecordingTarget())
    val recordingTarget: StateFlow<RecordingTarget> = _recordingTarget.asStateFlow()

    /**
     * The SAF tree URI the user granted for USB recordings (a `content://` document-tree URI), or
     * null if none has been picked. Persisted as a string; a matching persistable permission is
     * taken when it is chosen, so the grant survives restarts.
     */
    private val _usbTreeUri = MutableStateFlow(prefs.getString(KEY_USB_TREE, null))
    val usbTreeUri: StateFlow<String?> = _usbTreeUri.asStateFlow()

    /** A friendly name for the chosen USB folder (e.g. the DocumentFile's name), for display. */
    private val _usbFolderLabel = MutableStateFlow(prefs.getString(KEY_USB_LABEL, null))
    val usbFolderLabel: StateFlow<String?> = _usbFolderLabel.asStateFlow()

    /** Save (or clear, with null) the granted USB tree URI and its display label together. */
    fun setUsbTree(treeUri: String?, label: String?) {
        prefs.edit()
            .putString(KEY_USB_TREE, treeUri)
            .putString(KEY_USB_LABEL, label)
            .apply()
        _usbTreeUri.value = treeUri
        _usbFolderLabel.value = label
    }

    /** SMB / NAS connection. Stored on-device only, exactly like provider credentials. */
    private val _smbHost = MutableStateFlow(prefs.getString(KEY_SMB_HOST, "").orEmpty())
    val smbHost: StateFlow<String> = _smbHost.asStateFlow()

    private val _smbShare = MutableStateFlow(prefs.getString(KEY_SMB_SHARE, "").orEmpty())
    val smbShare: StateFlow<String> = _smbShare.asStateFlow()

    /** Sub-folder within the share, e.g. `Recordings`. Blank = share root. */
    private val _smbFolder = MutableStateFlow(prefs.getString(KEY_SMB_FOLDER, "OpenTV").orEmpty())
    val smbFolder: StateFlow<String> = _smbFolder.asStateFlow()

    private val _smbUser = MutableStateFlow(prefs.getString(KEY_SMB_USER, "").orEmpty())
    val smbUser: StateFlow<String> = _smbUser.asStateFlow()

    private val _smbPassword = MutableStateFlow(prefs.getString(KEY_SMB_PASS, "").orEmpty())
    val smbPassword: StateFlow<String> = _smbPassword.asStateFlow()

    /** The folder that a NAS shares over NFS. Apart from the SMB one, so that recordings on either can be played. */
    private val _nfs = MutableStateFlow(
        NfsConfig(
            host = prefs.getString(KEY_NFS_HOST, "").orEmpty(),
            export = prefs.getString(KEY_NFS_EXPORT, "").orEmpty(),
            folder = prefs.getString(KEY_NFS_FOLDER, "OpenTV").orEmpty(),
            ids = prefs.getString(KEY_NFS_IDS, "").orEmpty(),
        ),
    )
    val nfs: StateFlow<NfsConfig> = _nfs.asStateFlow()

    fun setNfs(config: NfsConfig) {
        prefs.edit()
            .putString(KEY_NFS_HOST, config.host)
            .putString(KEY_NFS_EXPORT, config.export)
            .putString(KEY_NFS_FOLDER, config.folder)
            .putString(KEY_NFS_IDS, config.ids)
            .apply()
        _nfs.value = config
    }

    fun setRecordingTarget(target: RecordingTarget) {
        prefs.edit().putString(KEY_REC_TARGET, target.name).apply()
        _recordingTarget.value = target
    }

    fun setSmbConfig(host: String, share: String, folder: String, user: String, password: String) {
        prefs.edit()
            .putString(KEY_SMB_HOST, host.trim())
            .putString(KEY_SMB_SHARE, share.trim())
            .putString(KEY_SMB_FOLDER, folder.trim())
            .putString(KEY_SMB_USER, user)
            .putString(KEY_SMB_PASS, password)
            .apply()
        _smbHost.value = host.trim()
        _smbShare.value = share.trim()
        _smbFolder.value = folder.trim()
        _smbUser.value = user
        _smbPassword.value = password
    }

    private fun readRecordingTarget(): RecordingTarget =
        runCatching { RecordingTarget.valueOf(prefs.getString(KEY_REC_TARGET, null) ?: "") }
            .getOrDefault(RecordingTarget.INTERNAL)

    // ---- NAS ("cloud") sync ------------------------------------------------------------------

    /**
     * A stable, random id for this install. It names this device's bundle file in the NAS sync
     * folder, so every device writes its own file and reads the others'. Generated once, on first
     * read, then persisted — distinct per device without needing any hardware identifier.
     */
    val syncDeviceId: String
        get() = prefs.getString(KEY_SYNC_DEVICE_ID, null) ?: java.util.UUID.randomUUID().toString()
            .also { prefs.edit().putString(KEY_SYNC_DEVICE_ID, it).apply() }

    /** Whether to run a NAS sync automatically each time the app is opened. Off by default. */
    private val _nasAutoSync = MutableStateFlow(prefs.getBoolean(KEY_NAS_AUTO_SYNC, false))
    val nasAutoSync: StateFlow<Boolean> = _nasAutoSync.asStateFlow()

    fun setNasAutoSync(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NAS_AUTO_SYNC, enabled).apply()
        _nasAutoSync.value = enabled
    }

    // ---- Catalogue freshness & TMDB ----------------------------------------------------------

    /**
     * When one source's VOD (movies + series) catalogue was last fetched, in epoch millis; 0 =
     * never. A provider's 40k-title VOD list is expensive to re-download and re-write, so
     * [app.opentv.ui.VodViewModel.ensureVodLoaded] uses this to skip the sync on a warm launch and
     * show the already-stored rows instantly — the fetch only runs on first load or once this goes
     * stale. Kept per source so one provider that keeps failing does not make the others re-sync
     * on every launch. Not a flow: it is read when Movies/Shows opens.
     */
    fun vodSyncedAtMillis(sourceId: Long): Long = prefs.getLong("$KEY_VOD_SYNCED_AT:$sourceId", 0L)

    fun setVodSyncedAtMillis(sourceId: Long, value: Long) {
        prefs.edit().putLong("$KEY_VOD_SYNCED_AT:$sourceId", value).apply()
    }

    /** Of a provider with several servers, which is in use. One that is gone isn't asked first again each time the app starts. */
    val serversInUse: ProviderServers.Memory = object : ProviderServers.Memory {
        override fun get(sourceId: Long): String? = prefs.getString("$KEY_SERVER_IN_USE:$sourceId", null)

        override fun set(sourceId: Long, server: String?) = prefs.edit().putString("$KEY_SERVER_IN_USE:$sourceId", server).apply()
    }

    /** Forgets every source's VOD freshness stamp (and the old single stamp), so the next open re-syncs. */
    private fun SharedPreferences.Editor.clearVodSyncStamps(): SharedPreferences.Editor {
        prefs.all.keys.filter { it == KEY_VOD_SYNCED_AT || it.startsWith("$KEY_VOD_SYNCED_AT:") }
            .forEach { remove(it) }
        return this
    }

    /**
     * The user's own TMDB API key (v3 auth), stored on-device only exactly like provider
     * credentials, used to fill in artwork/metadata a provider left blank. Blank = the TMDB
     * fallback is off. Each user brings their own key, so no single key carries everyone's traffic.
     */
    private val _tmdbApiKey = MutableStateFlow(prefs.getString(KEY_TMDB_KEY, "").orEmpty())
    val tmdbApiKey: StateFlow<String> = _tmdbApiKey.asStateFlow()

    fun setTmdbApiKey(key: String) {
        val trimmed = key.trim()
        prefs.edit().putString(KEY_TMDB_KEY, trimmed).apply()
        _tmdbApiKey.value = trimmed
    }

    // ---- Stremio add-ons ---------------------------------------------------------------------

    /**
     * The user's Stremio add-ons, stored on-device as JSON. OpenTV ships with none; each entry is a
     * manifest URL the user pasted (a debrid key, if any, is baked into that URL on the add-on's own
     * site — never entered here). Empty = the whole feature stays inert.
     */
    private val _stremioAddons = MutableStateFlow(readStremioAddons())
    val stremioAddons: StateFlow<List<StremioAddon>> = _stremioAddons.asStateFlow()

    fun addStremioAddon(addon: StremioAddon) {
        val deduped = _stremioAddons.value.filterNot { it.manifestUrl.equals(addon.manifestUrl, ignoreCase = true) }
        persistStremioAddons(deduped + addon)
    }

    fun removeStremioAddon(manifestUrl: String) {
        persistStremioAddons(_stremioAddons.value.filterNot { it.manifestUrl == manifestUrl })
    }

    private fun persistStremioAddons(list: List<StremioAddon>) {
        prefs.edit().putString(KEY_STREMIO_ADDONS, addonJson.encodeToString(list)).apply()
        _stremioAddons.value = list
    }

    private fun readStremioAddons(): List<StremioAddon> =
        runCatching {
            prefs.getString(KEY_STREMIO_ADDONS, null)?.let { addonJson.decodeFromString<List<StremioAddon>>(it) }
        }.getOrNull() ?: emptyList()

    // ---- Guide suggestion --------------------------------------------------------------------

    /**
     * Name of a built-in guide feed the app thinks would help this device, or null.
     *
     * The region is inferred from channel names, which is usually right — but acting on it means
     * downloading from a third-party EPG host the user never asked for. Guessing correctly is not
     * consent, so detection only sets this value; Settings → TV guide offers it with Accept /
     * Not now, and accepting is the only thing that ever enables the feed.
     */
    private val _epgSuggestion = MutableStateFlow(
        prefs.getString(KEY_EPG_SUGGESTION, null)?.takeIf { it.isNotBlank() },
    )
    val epgSuggestion: StateFlow<String?> = _epgSuggestion.asStateFlow()

    fun setEpgSuggestion(name: String?) {
        val value = name?.takeIf { it.isNotBlank() }
        prefs.edit().apply {
            if (value == null) remove(KEY_EPG_SUGGESTION) else putString(KEY_EPG_SUGGESTION, value)
        }.apply()
        _epgSuggestion.value = value
    }

    private fun readStringList(key: String): List<String> =
        runCatching {
            prefs.getString(key, null)?.let { addonJson.decodeFromString<List<String>>(it) }
        }.getOrNull() ?: emptyList()

    private fun persistStringList(key: String, list: List<String>) {
        prefs.edit().putString(key, addonJson.encodeToString(list)).apply()
    }

    companion object {
        private const val KEY_THEME = "theme_mode"
        private const val KEY_COLOR_THEME = "color_theme"
        private const val KEY_PURE_BLACK = "pure_black"
        private const val KEY_FULL_SCREEN = "full_screen"
        private const val KEY_ASK_BEFORE_LEAVING = "ask_before_leaving"
        private const val KEY_ASK_ABOUT_BACKGROUND = "ask_about_background"
        private const val KEY_UI_SCALE = "ui_scale"
        private const val KEY_UI_SCALE_PERCENT = "ui_scale_percent"
        private const val KEY_GUIDE_SCALE_PERCENT = "guide_scale_percent"
        private const val KEY_APP_MODE = "app_mode"
        private const val KEY_CHANNEL_LAYOUT = "channel_layout"
        private const val KEY_PLAYLIST_MODE = "playlist_mode"
        private const val KEY_SUBTITLES = "subtitles_enabled"
        private const val KEY_LIVE_CLOCK = "live_clock"
        private const val KEY_STATS_OVERLAY = "stats_overlay_enabled"
        private const val KEY_SYSTEM_KEYBOARD = "system_keyboard"
        private const val KEY_SEARCH_INCLUDE_HIDDEN = "search_include_hidden"
        private const val KEY_AUTO_SWITCH = "auto_switch_on_buffering"
        private const val KEY_USE_OPTIMISED = "use_optimised_copies"
        private const val KEY_OPTIMISE_SCOPE = "optimise_scope"
        private const val KEY_OPTIMISE_CATS = "optimise_categories"
        private const val KEY_OPTIMISE_NIGHTLY = "optimise_nightly"
        private const val KEY_BUFFER_PRESET = "buffer_preset"
        private const val KEY_DECODER = "decoder_preference"
        private const val KEY_GUIDE_HISTORY = "guide_history"
        private const val KEY_PREVIEW_VIDEO = "guide_preview_video"
        private const val KEY_LITE_MODE = "lite_mode"
        private const val KEY_LITE_MODE_UNTOLD = "lite_mode_untold"
        private const val KEY_PREVIEW_SOUND = "guide_preview_sound"
        private const val KEY_GUIDE_INDICATORS = "guide_indicators"
        private const val KEY_GUIDE_DESCRIPTION_FIRST = "guide_description_first"
        private const val KEY_GUIDE_HOURS = "guide_hours"
        private const val KEY_GUIDE_LOGOS = "guide_logos"
        private const val KEY_GUIDE_TWO_LINES = "guide_two_lines"
        private const val KEY_GUIDE_HIGHLIGHT = "guide_highlight"
        private const val KEY_COMPACT_GUIDE = "compact_guide"
        private const val KEY_CHANNEL_NUMBERS = "channel_numbers"
        private const val KEY_GUIDE_TIME_LINE = "guide_time_line"
        private const val KEY_GUIDE_WRAP_NAMES = "guide_wrap_names"
        private const val KEY_GUIDE_OUTLINE = "guide_outline"
        private const val KEY_GUIDE_GOES_ROUND = "guide_goes_round"
        private const val KEY_PREVIEW_MODE = "guide_preview_mode"
        private const val KEY_PIN_HASH = "parental_pin_hash"
        private const val KEY_HIDDEN_CATS = "hidden_categories"
        private const val KEY_OFF_CATS = "off_categories"
        private const val KEY_LOCKED_CHANNELS = "locked_channels"
        private const val KEY_CHANNEL_DECODERS = "channel_decoders"

        /** The [lockedChannels] key for one channel copy. */
        fun channelLockKey(sourceId: Long, streamId: String): String = "$sourceId|$streamId"
        private const val KEY_HIDDEN_LANGS = "hidden_languages"

        /** The [offCategories] key for one provider category. */
        fun categoryKey(sourceId: Long, categoryId: String?): String = "$sourceId|$categoryId"
        private const val KEY_USER_HIDDEN_LIVE_CATS = "user_hidden_live_cats"
        private const val KEY_LIVE_CAT_ORDER = "live_cat_order"
        private const val KEY_USER_HIDDEN_MOVIE_CATS = "user_hidden_movie_cats"
        private const val KEY_MOVIE_CAT_ORDER = "movie_cat_order"
        private const val KEY_USER_HIDDEN_SERIES_CATS = "user_hidden_series_cats"
        private const val KEY_SERIES_CAT_ORDER = "series_cat_order"
        private const val KEY_ACTIVE_PROFILE = "active_profile_id"
        private const val KEY_RESUME_LAST = "resume_last_channel"
        private const val KEY_START_ON_FAVOURITES = "start_on_favourites"
        private const val KEY_FAVOURITE_ORDER = "favourite_channel_order"
        private const val KEY_FAVOURITES_DOUBLED = "favourites_may_be_doubled"
        private const val KEY_WITHOUT_LOGIN = "providers_without_login"
        private const val KEY_EXTERNAL_PLAYER = "external_player_default"
        private const val KEY_INVERT_CHANNELS = "invert_channel_keys"
        private const val KEY_RESUME_NEXT = "resume_on_next_launch"
        private const val KEY_CONTENT_LIVE = "content_live"
        private const val KEY_CONTENT_MOVIES = "content_movies"
        private const val KEY_CONTENT_SERIES = "content_series"
        private const val KEY_LAST_CHANNEL = "last_channel_id"
        private const val KEY_LAST_CHOSEN = "last_chosen_id"
        private const val KEY_ANTENNA_REGION = "antenna_region_"
        private const val KEY_DELAYED_GUIDES = "delayed_tuner_guides"
        private const val KEY_IDLE_ANTENNA_GUIDE = "idle_antenna_guide"
        private const val KEY_RESIZE_MODE = "player_resize_mode"
        private const val KEY_LANGUAGE = "language_tag"

        /**
         * Reads the saved language tag straight from prefs, for use in attachBaseContext before
         * the settings singleton (or anything else) is initialised. Blank = follow the device.
         */
        fun savedLanguageTag(context: Context): String =
            context.getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)
                .getString(KEY_LANGUAGE, "").orEmpty()
        private const val KEY_REC_TARGET = "recording_target"
        private const val KEY_SMB_HOST = "smb_host"
        private const val KEY_SMB_SHARE = "smb_share"
        private const val KEY_SMB_FOLDER = "smb_folder"
        private const val KEY_SMB_USER = "smb_user"
        private const val KEY_SMB_PASS = "smb_password"
        private const val KEY_NFS_HOST = "nfs_host"
        private const val KEY_NFS_EXPORT = "nfs_export"
        private const val KEY_NFS_FOLDER = "nfs_folder"
        private const val KEY_NFS_IDS = "nfs_ids"
        private const val KEY_USB_TREE = "usb_tree_uri"
        private const val KEY_USB_LABEL = "usb_folder_label"
        private const val KEY_SYNC_DEVICE_ID = "sync_device_id"
        private const val KEY_NAS_AUTO_SYNC = "nas_auto_sync"
        private const val KEY_VOD_SYNCED_AT = "vod_synced_at"
        private const val KEY_SERVER_IN_USE = "server_in_use"
        private const val KEY_TMDB_KEY = "tmdb_api_key"
        private const val KEY_STREMIO_ADDONS = "stremio_addons"
        private const val KEY_EPG_SUGGESTION = "epg_suggestion"
        private const val KEY_PAD_START = "rec_pad_start_min"
        private const val KEY_PAD_END = "rec_pad_end_min"
        private const val KEY_REC_AUTOSWITCH = "rec_auto_switch"
        private const val KEY_REC_ENABLED = "recording_enabled"
        private const val KEY_LIVE_PAUSE = "live_pause_enabled"
        private const val KEY_LIVE_TOOLBAR = "live_toolbar"
        private const val KEY_ZAP_DELAY = "zap_delay_millis"
        private const val KEY_SKIP_DEAD_CHANNELS = "skip_dead_channels"
        private const val KEY_TELL_OF_UPDATES = "tell_of_updates"
        private const val KEY_PREVIEW_DELAY = "guide_preview_delay_millis"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_REMINDER_LEAD = "reminder_lead_minutes"
        private const val KEY_EPG_REFRESH_HOURS = "epg_refresh_hours"
        private const val KEY_EPG_OFFSETS = "epg_offsets"

        /** The full-screen player's own surf debounce, which is what the zap delay replaces. */
        const val DEFAULT_ZAP_DELAY_MILLIS = 350
        const val DEFAULT_PREVIEW_DELAY_MILLIS = 700
        const val MAX_DELAY_MILLIS = 3_000
        const val MAX_REMINDER_LEAD_MINUTES = 60
        const val DEFAULT_EPG_REFRESH_HOURS = 6
        /** Wide enough for a guide published in the wrong zone anywhere on Earth, and no wider. */
        const val MAX_EPG_OFFSET_MINUTES = 14 * 60

        /**
         * Keys a backup never carries: they describe this device rather than the viewer's choices
         * (an id on this install, a storage grant, a sync identity) or are re-derived on launch.
         */
        val DEVICE_ONLY_KEYS: Set<String> = setOf(
            KEY_SYNC_DEVICE_ID, KEY_USB_TREE, KEY_USB_LABEL, KEY_LAST_CHANNEL, KEY_LAST_CHOSEN, KEY_RESUME_NEXT,
            KEY_FAVOURITE_ORDER, KEY_FAVOURITES_DOUBLED, KEY_WITHOUT_LOGIN, KEY_EPG_SUGGESTION, KEY_UI_SCALE, KEY_OPTIMISE_CATS,
            // TV or phone is a fact about the device: a phone's backup must not turn a TV box into a phone.
            KEY_APP_MODE,
            // So are the bars Android shows on it, and what it allows.
            KEY_FULL_SCREEN, KEY_ASK_ABOUT_BACKGROUND,
            // How much memory it has, too.
            KEY_LITE_MODE, KEY_LITE_MODE_UNTOLD,
            // It corrects this room's speakers.
            KEY_AUDIO_DELAY,
            KEY_RADIO_NOTIFICATION_ASKED,
            // About the guide on this device's own disk.
            KEY_SPORTS_MARK, KEY_SPORTS_UNTIL,
            // And about its own tuner.
            KEY_DELAYED_GUIDES, KEY_IDLE_ANTENNA_GUIDE,
        )

        /** Prefix-matched device-only keys (one entry per provider). */
        val DEVICE_ONLY_PREFIXES: Set<String> = setOf("$KEY_VOD_SYNCED_AT:", "$KEY_SERVER_IN_USE:", KEY_ANTENNA_REGION)

        /** Keys that are secrets: carried only when the viewer asks for credentials in the file. */
        val SECRET_KEYS: Set<String> = setOf(KEY_SMB_PASS, KEY_TMDB_KEY, KEY_PIN_HASH)

        /**
         * [value] as it goes into a file that is to hold no logins; null if it stays out altogether.
         *
         * An add-on keeps what its user set up in its address, and that can be the key of a paid
         * account. Only an address that has nothing besides the server is free of that.
         */
        fun withoutSecrets(key: String, value: Any?): Any? = when (key) {
            in SECRET_KEYS -> null
            KEY_STREMIO_ADDONS -> runCatching {
                val json = Json { ignoreUnknownKeys = true }
                json.decodeFromString<List<StremioAddon>>(value as String)
                    .filter { Regex("https?://[^/@?#]+/manifest\\.json", RegexOption.IGNORE_CASE).matches(it.manifestUrl) }
                    .ifEmpty { null }?.let { json.encodeToString(it) }
            }.getOrNull()
            else -> value
        }

        /** String-set keys whose entries begin `sourceId|`, which a restore has to renumber. */
        val SOURCE_SCOPED_SET_KEYS: Set<String> = setOf(KEY_OFF_CATS, KEY_LOCKED_CHANNELS, KEY_CHANNEL_DECODERS)

        private const val KEY_TIMESHIFT_MINUTES = "timeshift_minutes"
        private const val KEY_AUTO_FRAME_RATE = "auto_frame_rate"
        private const val KEY_MV_PHONE_NOTICE = "mv_phone_notice_seen"
        private const val KEY_AUDIO_DELAY = "audio_delay_millis"
        private const val KEY_RADIO_NOTIFICATION_ASKED = "radio_notification_asked"
        private const val KEY_SPORTS_MARK = "sports_guide_mark"
        private const val KEY_SPORTS_UNTIL = "sports_until_millis"
        private const val KEY_SUBTITLE_LOOK = "subtitle_look"
        private const val KEY_SUBTITLE_LANGUAGE = "subtitle_language"
        private const val KEY_AUTO_SUBTITLES = "auto_fetch_subtitles"
        private const val KEY_SUBTITLES_HARD_OF_HEARING = "subtitles_hard_of_hearing"
        private const val KEY_VOD_CLOCK = "vod_clock"
        private const val KEY_SKIP_MODE = "skip_mode"
        private const val KEY_SKIP_LOOKUP = "skip_lookup"
        const val DEFAULT_TIMESHIFT_MINUTES = 30
        const val MIN_TIMESHIFT_MINUTES = 5
        const val MAX_TIMESHIFT_MINUTES = 120

        @Volatile private var instance: AppSettings? = null

        fun get(context: Context): AppSettings =
            instance ?: synchronized(this) {
                instance ?: AppSettings(context).also { instance = it }
            }

        /**
         * The stored buffer preset, read straight from the preferences.
         *
         * The singleton reads the same file when it is created, but a value written by
         * another process — or by the settings screen a moment ago — is only visible here.
         * The player asks at the moment a playback session opens, which is the moment the
         * answer has to be right.
         */
        fun savedBufferPreset(context: Context): BufferPreset =
            runCatching {
                BufferPreset.fromStoredValue(
                    context.applicationContext
                        .getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)
                        .getString(KEY_BUFFER_PRESET, null),
                )
            }.getOrDefault(BufferPreset.DEFAULT)

        /** The stored guide history, read straight from the preferences. */
        fun savedGuideHistory(context: Context): GuideHistory =
            runCatching {
                GuideHistory.fromStoredValue(
                    context.applicationContext
                        .getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)
                        .getString(KEY_GUIDE_HISTORY, null),
                )
            }.getOrDefault(GuideHistory.ONE_DAY)

        /** The stored decoder preference, read straight from the preferences. */
        fun savedDecoderPreference(context: Context): DecoderPreference =
            runCatching {
                DecoderPreference.fromStoredValue(
                    context.applicationContext
                        .getSharedPreferences("opentv_settings", Context.MODE_PRIVATE)
                        .getString(KEY_DECODER, null),
                )
            }.getOrDefault(DecoderPreference.AUTO)
    }
}
