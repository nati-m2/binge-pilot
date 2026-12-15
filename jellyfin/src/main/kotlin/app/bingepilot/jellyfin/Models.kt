package app.bingepilot.jellyfin

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Jellyfin's JSON (PascalCase). Only the fields we use; the rest is ignored.

@Serializable
data class PublicInfo(
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Id") val id: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("LocalAddress") val localAddress: String? = null,
    @SerialName("ProductName") val productName: String? = null,
)

@Serializable
data class QuickConnect(
    @SerialName("Secret") val secret: String,
    @SerialName("Code") val code: String,
    @SerialName("Authenticated") val authenticated: Boolean = false,
)

@Serializable
data class AuthResult(
    @SerialName("User") val user: User? = null,
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String? = null,
)

@Serializable
data class User(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("HasPassword") val hasPassword: Boolean = true,
    @SerialName("Policy") val policy: Policy? = null,
)

@Serializable
data class Policy(
    @SerialName("IsAdministrator") val isAdministrator: Boolean = false,
    @SerialName("EnableContentDeletion") val enableContentDeletion: Boolean = false,
    /** Search, download and delete subtitles (RemoteSearch); admins always may. */
    @SerialName("EnableSubtitleManagement") val enableSubtitleManagement: Boolean = false,
)

@Serializable
internal data class ItemsResult(
    @SerialName("Items") val items: List<BaseItem> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int? = null,
)

@Serializable
data class BaseItem(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("SortName") val sortName: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("OriginalTitle") val originalTitle: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("Taglines") val taglines: List<String> = emptyList(),
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("DateCreated") val dateCreated: String? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("CriticRating") val criticRating: Double? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("ParentId") val parentId: String? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("SeasonName") val seasonName: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeriesPrimaryImageTag") val seriesPrimaryImageTag: String? = null,
    @SerialName("ParentPrimaryImageItemId") val parentPrimaryImageItemId: String? = null,
    @SerialName("ParentPrimaryImageTag") val parentPrimaryImageTag: String? = null,
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropImageTags: List<String> = emptyList(),
    @SerialName("ParentThumbItemId") val parentThumbItemId: String? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
    @SerialName("UserData") val userData: UserData? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RecursiveItemCount") val recursiveItemCount: Int? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String> = emptyMap(),
    @SerialName("Studios") val studios: List<NameId> = emptyList(),
    @SerialName("GenreItems") val genreItems: List<NameId> = emptyList(),
    @SerialName("People") val people: List<Person> = emptyList(),
    @SerialName("MediaSources") val mediaSources: List<MediaSource> = emptyList(),
    @SerialName("Chapters") val chapters: List<ChapterInfo> = emptyList(),
    @SerialName("Role") val role: String? = null,
)

@Serializable
data class UserData(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("UnplayedItemCount") val unplayedItemCount: Int? = null,
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null,
)

@Serializable
data class NameId(
    @SerialName("Name") val name: String = "",
    @SerialName("Id") val id: String? = null,
)

@Serializable
data class Person(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String = "",
    @SerialName("Role") val role: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null,
)

@Serializable
data class ChapterInfo(
    @SerialName("StartPositionTicks") val startPositionTicks: Long = 0,
    @SerialName("Name") val name: String? = null,
    @SerialName("ImageTag") val imageTag: String? = null,
)

@Serializable
data class MediaSource(
    @SerialName("Id") val id: String,
    @SerialName("Path") val path: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean = true,
    @SerialName("MediaStreams") val mediaStreams: List<MediaStream> = emptyList(),
    @SerialName("Protocol") val protocol: String? = null,
)

@Serializable
data class MediaStream(
    @SerialName("Index") val index: Int,
    @SerialName("Type") val type: String,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("Profile") val profile: String? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("IsTextSubtitleStream") val isTextSubtitleStream: Boolean = false,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("BitDepth") val bitDepth: Int? = null,
    @SerialName("RealFrameRate") val realFrameRate: Double? = null,
    @SerialName("ColorTransfer") val colorTransfer: String? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("DvProfile") val dvProfile: Int? = null,
    @SerialName("DvBlSignalCompatibilityId") val dvBlSignalCompatibilityId: Int? = null,
    @SerialName("DeliveryUrl") val deliveryUrl: String? = null,
)

/** One media segment (10.10+): intro, outro, recap... Times in ticks. */
@Serializable
data class MediaSegment(
    @SerialName("Type") val type: String = "",
    @SerialName("StartTicks") val startTicks: Long = 0,
    @SerialName("EndTicks") val endTicks: Long = 0,
)

@Serializable
internal data class SegmentsResult(@SerialName("Items") val items: List<MediaSegment> = emptyList())

/** Body of /Sessions/Playing, /Progress and /Stopped. */
@Serializable
internal data class PlaybackReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("CanSeek") val canSeek: Boolean = true,
)

@Serializable
internal data class PasswordLogin(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val pw: String,
)

@Serializable
internal data class SecretBody(@SerialName("Secret") val secret: String)

/** 100 ns units, as Jellyfin keeps every time. */
internal const val TICKS_PER_MS = 10_000L

/** One subtitle a server plugin (OpenSubtitles) found. */
@Serializable
data class RemoteSubtitle(
    @SerialName("Id") val id: String? = null,
    @SerialName("ProviderName") val providerName: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("ThreeLetterISOLanguageName") val language: String? = null,
    @SerialName("DownloadCount") val downloadCount: Int? = null,
    @SerialName("IsHashMatch") val isHashMatch: Boolean? = null,
    @SerialName("HearingImpaired") val hearingImpaired: Boolean? = null,
    @SerialName("AiTranslated") val aiTranslated: Boolean? = null,
    @SerialName("MachineTranslated") val machineTranslated: Boolean? = null,
)

@Serializable
data class LibraryOptionsInfo(@SerialName("SubtitleFetchers") val subtitleFetchers: List<NamedOption> = emptyList())

@Serializable
data class NamedOption(@SerialName("Name") val name: String? = null)
