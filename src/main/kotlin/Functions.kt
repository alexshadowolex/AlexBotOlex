
import com.adamratzman.spotify.SpotifyException
import com.adamratzman.spotify.endpoints.pub.SearchApi
import com.adamratzman.spotify.models.SimpleArtist
import com.adamratzman.spotify.models.Track
import com.adamratzman.spotify.utils.Market
import com.github.twitch4j.TwitchClient
import com.github.twitch4j.chat.TwitchChat
import com.github.twitch4j.chat.events.channel.RaidEvent
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.client.util.store.FileDataStoreFactory
import com.google.api.services.sheets.v4.Sheets
import com.google.api.services.sheets.v4.SheetsScopes
import com.google.api.services.sheets.v4.model.ValueRange
import commands.twitchOnly.TtsMonsterVoice
import commands.twitchOnly.TtsMonsterVoicesResponse
import config.CacheConfig
import config.GoogleSpreadSheetConfig
import config.SpotifyConfig
import config.TwitchBotConfig
import dev.kord.core.Kord
import dev.kord.core.behavior.channel.createEmbed
import dev.kord.core.entity.channel.TextChannel
import dev.kord.core.supplier.EntitySupplyStrategy
import handler.ClipPlayerHandler
import handler.CommandHandlerScope
import handler.commands
import io.ktor.client.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.logging.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.plugins.autohead.*
import io.ktor.server.plugins.partialcontent.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import org.apache.commons.lang.time.DurationFormatUtils
import ui.SwitchStateVariables
import ui.clipOverlayPage
import java.awt.Color
import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.PrintStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.Paths
import java.time.format.DateTimeFormatterBuilder
import java.util.*
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import kotlin.system.exitProcess
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaInstant

// Twitch Functions
fun handleRaidEvent(raidEvent: RaidEvent, twitchClient: TwitchClient) {
    logger.info("Called handleRaidEvent")
    val raiderId = raidEvent.raider.id
    val raiderName = raidEvent.raider.name

    logger.info("Raider name: $raiderName | Raider ID: $raiderId")

    sendMessageToTwitchChatAndLogIt(raidEvent.twitchChat, "!so $raiderName")

    try {
        val response = twitchClient.helix.sendShoutout(
            TwitchBotConfig.chatAccountToken,
            TwitchBotConfig.channelAccountId,
            raiderId,
            TwitchBotConfig.chatAccountId
        )

        logger.error("response.executionException.stackTrace: ${response.executionException.stackTrace}")
        logger.error("response.executionException.cause: ${response.executionException.cause}")
        logger.error("response.executionException.message: ${response.executionException.message}")
        logger.error("response.executionTimeInMilliseconds: ${response.executionTimeInMilliseconds}")
        logger.error("response.failedExecutionException.stackTrace: ${response.failedExecutionException.stackTrace}")
        logger.error("response.failedExecutionException.cause: ${response.failedExecutionException.cause}")
        logger.error("response.failedExecutionException.message: ${response.failedExecutionException.message}")
        logger.error("response.isExecutedInThread: ${response.isExecutedInThread}")
        logger.error("response.isExecutionComplete: ${response.isExecutionComplete}")
        logger.error("response.isFailedExecution: ${response.isFailedExecution}")
        logger.error("response.isSuccessfulExecution: ${response.isSuccessfulExecution}")
        logger.error("response.isResponseRejected: ${response.isResponseRejected}")
        logger.error("response.isResponseTimedOut: ${response.isResponseTimedOut}")
        logger.error("response.metrics: ${response.metrics}")

        logger.info("Issued Shoutout successfully")
    } catch (e: Exception) {
        logger.error("Something went wrong when sending the Shoutout", e)
    }
}

fun isCommandDisabled(commandEnabled: Boolean, userName: String): Boolean {
    return !commandEnabled && userName != TwitchBotConfig.channel
}

fun sendCommandDisabledMessage(messagePrefix: String, chat: TwitchChat) {
    sendMessageToTwitchChatAndLogIt(
        chat = chat,
        message = "$messagePrefix is disabled ${TwitchBotConfig.commandDisabledEmote1} " +
            "Now suck my ${TwitchBotConfig.commandDisabledEmote2}")
}

fun startQuoteMessageGetter(chat: TwitchChat) {
    backgroundCoroutineScope.launch {
        while (isActive) {
            sendMessageToTwitchChatAndLogIt(chat, TwitchBotConfig.quoteMessage)
            delay(TwitchBotConfig.quoteMessageDelayMinutes)
        }
    }
}

// Spotify Functions
/**
 * Handles a song request query from Twitch chat.
 *
 * Attempts to add the song to the Spotify queue, providing feedback to the user
 * in Twitch chat.
 * Returns whether the song was successfully added.
 *
 * @param chat the [TwitchChat] instance to send messages
 * @param query the search query or Spotify link
 * @return true if the song was successfully queued, false otherwise
 */
suspend fun handleSongRequestQuery(chat: TwitchChat, query: String): Boolean {
    logger.info("called handleSongRequestQuery with query $query")
    var success = true
    try {
        val message = updateQueue(query).let { result ->
            val track = result.track
            if(track != null) {
                "Song ${createSongString(track.name, track.artists)} has been added to the queue " +
                        TwitchBotConfig.songRequestEmotes.run {
                            if(this.isNotEmpty()) {
                                this.random()
                            } else {
                                ""
                            }
                        }
            } else {
                success = false
                "Couldn't add song to the queue. ${result.songRequestResultExplanation}"
            }
        }
        sendMessageToTwitchChatAndLogIt(chat, message)

    } catch (e: Exception) {
        logger.error("Something went wrong in handleSongRequestQuery ", e)
        success = false
    }

    return success
}


/**
 * Adds a song to the Spotify playback queue based on a search query or direct link.
 *
 * Performs checks for blocked songs/artists and maximum length, logging
 * all relevant events. Returns the track and an explanation message.
 *
 * @param query a search string or Spotify track link
 * @return a [SongRequestResult] containing the track (or null) and a result explanation
 */
private suspend fun updateQueue(query: String): SongRequestResult {
    logger.info("called updateQueue with query $query")
    val result = try {
        getSongIdFromSpotifyDirectLink(query)?.let {
            getSpotifyTrackById(it)
        } ?: run {
            if(isUrlSpotifyDirectLink(Url(query))) {
                return SongRequestResult(
                    track = null,
                    songRequestResultExplanation = "Spotify link is not a link to a song."
                )
            }
            getSpotifyTrackByQuery(query)
        } ?: return SongRequestResult(
            track = null,
            songRequestResultExplanation = "No Result when searching for song."
        )
    } catch (e: Exception) {
        logger.error("Error while searching for track:", e)
        return SongRequestResult(
            track = null,
            songRequestResultExplanation = "Exception when accessing spotify endpoints for searching the song."
        )
    }

    logger.info("Result after accessing spotify endpoints: $result")

    if(result.length.milliseconds > SpotifyConfig.maximumLengthSongRequest) {
        logger.info("Song length ${result.length / 60000f} was longer than ${SpotifyConfig.maximumLengthSongRequest}")
        return SongRequestResult(
            track = null,
            songRequestResultExplanation = "The song was longer than ${SpotifyConfig.maximumLengthSongRequest}."
        )
    }

    try {
        spotifyClient.player.addItemToEndOfQueue(result.uri)
        logger.info("Added Song with URI ${result.uri.uri} successfully to the queue.")
    } catch (e: Exception) {
        val message = when(e) {
            is SpotifyException.BadRequestException -> {
                logger.error("Spotify player is not active.", e)
                "Spotify Player is currently not active. Click on the spotify play button strimmer!"
            }
            else -> {
                logger.error("An exception occurred while calling addItemToEndOfQueue: ", e)
                "Adding the song to the queue failed."
            }
        }
        return SongRequestResult(
            track = null,
            songRequestResultExplanation = message
        )
    }

    return SongRequestResult(
        track = result,
        songRequestResultExplanation = "Successfully added the song to the queue."
    )
}



/**
 * Extracts the Spotify track ID from a direct track URL.
 *
 * @param directLink a full Spotify track link
 * @return the track ID if valid, null otherwise
 */
fun getSongIdFromSpotifyDirectLink(directLink: String): String? {
    return Url(directLink).takeIf { isUrlSpotifyTrackDirectLink(it) }
        ?.encodedPath?.substringAfter("/track/")
}


/**
 * Determines whether the given URL is a direct Spotify link to a track.
 *
 * This validates both that the URL points to Spotify and that its path
 * explicitly references a track resource.
 *
 * @param url the URL to evaluate
 * @return true if the URL is a Spotify track link, false otherwise
 */
private fun isUrlSpotifyTrackDirectLink(url: Url): Boolean {
    return isUrlSpotifyDirectLink(url) && url.encodedPath.contains("/track/")
}


/**
 * Checks whether the given URL points to Spotify's web player domain.
 *
 * This function does not validate the resource type (track, album, playlist, etc.),
 * only that the URL originates from Spotify.
 *
 * @param url the URL to check
 * @return true if the URL belongs to Spotify, false otherwise
 */
private fun isUrlSpotifyDirectLink(url: Url): Boolean {
    return url.host == "open.spotify.com"
}


/**
 * Retrieves a Spotify track by its unique track ID using the Tracks API.
 *
 * Any API or network error is logged and results in a null return value.
 *
 * @param songId the Spotify track ID
 * @return the retrieved Track on success, or null if the request fails
 */
private suspend fun getSpotifyTrackById(songId: String): Track? {
    logger.info("called getSpotifyTrackById with ID: $songId")
    return try {
        spotifyClient.tracks.getTrack(
            track = songId,
            market = Market.DE
        )
    } catch (e: Exception) {
        logger.error("Exception while accessing tracks endpoint of spotify: ", e)
        null
    }
}


/**
 * Searches for a Spotify track using a free-text query.
 *
 * If the query is a Spotify direct link that does not point to a track,
 * the search is intentionally aborted to avoid unrelated results.
 *
 * @param query the search query string
 * @return the first matching Track on success, or null if none is found or an error occurs
 */
private suspend fun getSpotifyTrackByQuery(query: String): Track? {
    logger.info("called getSpotifyTrackByQuery with query: $query")
    if(isUrlSpotifyDirectLink(Url(query))) {
        logger.info("Query is a spotify direct link to something but not to a track. Aborting the search")
        return null
    }

    return try {
        spotifyClient.search.search(
            query = query,
            searchTypes = arrayOf(
                SearchApi.SearchType.Artist,
                SearchApi.SearchType.Album,
                SearchApi.SearchType.Track
            ),
            market = Market.DE,
            limit = 1
        ).tracks?.firstOrNull()
    } catch (e: Exception) {
        logger.error("Exception while accessing search endpoint of spotify: ", e)
        null
    }
}

suspend fun getCurrentSpotifySong(): Track? {
    return try {
        spotifyClient.player.getCurrentlyPlaying()?.item as Track
    } catch (_: Exception) {
        null
    }
}

/**
 * Builds a human-readable string representation of a song.
 *
 * The resulting format is:
 * `"Song Title" by Artist 1, Artist 2 and Artist 3`
 *
 * @param name the song title
 * @param artists the list of contributing artists
 * @return a formatted song description string
 */
fun createSongString(name: String, artists: List<SimpleArtist>): String {
    return "${name.addQuotationMarks()} by ${getArtistsString(artists)}"
}


/**
 * Formats a list of artists into a natural-language string.
 *
 * Artists are separated by commas, with the final two joined using "and".
 *
 * @param artists the list of artists
 * @return a readable concatenation of artist names
 */
fun getArtistsString(artists: List<SimpleArtist>): String {
    return artists.map { it.name }.let { artist ->
        listOf(
            artist.dropLast(1).joinToString(),
            artist.last()
        ).filter { it!!.isNotBlank() }.joinToString(" and ")
    }
}


/**
 * Queries the Spotify Player API to determine playback state, see
 * https://developer.spotify.com/documentation/web-api/reference/get-information-about-the-users-current-playback
 *
 * @return true if playback is active, false if paused or inactive, or null on error
 */
suspend fun isSpotifyPlaying(): Boolean? {
    val playbackEndpoint = "https://api.spotify.com/v1/me/player"
    val json = Json { ignoreUnknownKeys = true }

    val response = try {
        httpClient.get(playbackEndpoint) {
            header("Authorization", "Bearer ${spotifyClient.token.accessToken}")
        }
    } catch (e: Exception) {
        logger.error("An error occurred while sending request to player endpoint: ", e)
        return null
    }

    val isPlaying = when (response.status) {
        HttpStatusCode.OK -> {
            try {
                json.decodeFromString<SimplifiedSpotifyPlaybackResponse>(response.bodyAsText()).is_playing
            } catch (e: Exception) {
                logger.error("Exception while parsing Spotify Playback response: ", e)
                null
            }
        }
        // Player not active
        HttpStatusCode.NoContent -> {
            false
        }
        // Error cases (401, 403, 429)
        else -> {
            logger.error("An error occurred while accessing player endpoint. Code: ${response.status}. " +
                    "Message: ${response.bodyAsText()}"
            )
            //checkAndNotifyForInvalidRefreshToken()
            null
        }
    }

    return isPlaying
}


private const val CURRENT_SONG_FILE_NAME = "currentSong.txt"
private const val CURRENT_SONG_NAME_FILE_NAME = "currentSongName.txt"
private const val CURRENT_SONG_ARTISTS_FILE_NAME = "currentSongArtists.txt"
private const val CURRENT_SONG_ALBUM_IMAGE_FILE_NAME = "currentAlbumImage.jpg"
private const val DISPLAY_FILES_DIRECTORY = "data\\displayFiles"
/**
 * Starts a background coroutine that continuously fetches and persists
 * the currently playing Spotify song.
 *
 * On startup, required directories and files are created if missing.
 * While enabled, the current song information is refreshed every two seconds
 * and written to display files used by external systems (e.g., stream overlays).
 *
 * @param requestedByQueueHandler handler used to resolve and update request metadata
 */
fun startSpotifySongGetter() {
    logger.info("called startSpotifySongGetter")
    backgroundCoroutineScope.launch {
        createSongDisplayFolderAndFiles()

        while(isActive) {

            val isPlaying = isSpotifyPlaying()

            if(isPlaying == true || isPlaying == null) {
                val currentTrack = getCurrentSpotifySong()
                if (currentTrack == null) {
                    delay(1.seconds)
                    continue
                }

                currentSpotifySong = currentTrack

                downloadAndSaveAlbumImage(currentTrack)
                writeCurrentSongTextFiles(currentTrack)
            }

            delay(2.seconds)
        }
    }
}


/**
 * Writes the current song metadata to display text files.
 *
 * If the song was requested by a user, an additional file is populated
 * indicating the requesting username.
 *
 * @param currentTrack the currently playing Spotify track
 * @param currentRequestedByUsername the username that requested the song, or null
 */
private fun writeCurrentSongTextFiles(currentTrack: Track) {
    try {
        val currentSongInputString = createSongString(currentTrack.name, currentTrack.artists)

        File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_FILE_NAME")
            .writeText(currentSongInputString + " ".repeat(10))
        File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_NAME_FILE_NAME")
            .writeText(currentTrack.name)
        File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_ARTISTS_FILE_NAME")
            .writeText(getArtistsString(currentTrack.artists))
    } catch (e: Exception) {
        logger.error("Exception occurred while trying to save the song in files in writeCurrentSongTextFiles ", e)
    }
}


/**
 * Downloads and stores the album artwork of the current track.
 *
 * If the image resolution differs from the default 640x640 pixels,
 * it is resized before being saved.
 *
 * @param currentTrack the currently playing Spotify track
 */
private fun downloadAndSaveAlbumImage(currentTrack: Track) {
    try {
        val images = currentTrack.album.images
        if (images.isNotEmpty()) {
            val imageUrl = images.first().url
            val url = URL(imageUrl)
            val bufferedImageData = ImageIO.read(url)

            val defaultWidth = 640
            val defaultHeight = 640
            val isImageWidthWrong = bufferedImageData.width != defaultWidth
            val isImageHeightWrong = bufferedImageData.height != defaultHeight

            val imageBytes = if(isImageWidthWrong || isImageHeightWrong) {
                val resizedImage = bufferedImageData.getScaledInstance(defaultWidth, defaultHeight, Image.SCALE_DEFAULT)
                val newImageBuffer = BufferedImage(defaultWidth, defaultHeight, BufferedImage.TYPE_INT_RGB)
                newImageBuffer.graphics.drawImage(resizedImage, 0, 0, Color(0, 0, 0), null)

                val byteArrayOutputStream = ByteArrayOutputStream()
                ImageIO.write(newImageBuffer, "jpg", byteArrayOutputStream)

                byteArrayOutputStream.toByteArray()
            } else {
                url.readBytes()
            }

            File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_ALBUM_IMAGE_FILE_NAME").writeBytes(imageBytes)
        }
    } catch (e: Exception) {
        logger.error("Exception occurred while trying to get the image in downloadAndSaveAlbumImage ", e)
    }
}


/**
 * Ensures the song display directory and required files exist.
 *
 * Missing folders and files are created asynchronously on startup.
 */
private fun createSongDisplayFolderAndFiles() {
    backgroundCoroutineScope.launch {
        val displayFilesDirectory = File(DISPLAY_FILES_DIRECTORY)
        if (!displayFilesDirectory.exists() || !displayFilesDirectory.isDirectory) {
            displayFilesDirectory.mkdirs()
            logger.info("Created display file folder $DISPLAY_FILES_DIRECTORY")
        }

        listOf(
            File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_FILE_NAME"),
            File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_NAME_FILE_NAME"),
            File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_ARTISTS_FILE_NAME"),
            File("$DISPLAY_FILES_DIRECTORY\\$CURRENT_SONG_ALBUM_IMAGE_FILE_NAME")
        ).forEach { currentFile ->
            if (!currentFile.exists()) {
                withContext(Dispatchers.IO) {
                    try {
                        currentFile.createNewFile()
                        logger.info("Created current song display file ${currentFile.name}")
                    } catch (_: Exception) {
                        logger.error("Error while creating song display file ${currentFile.name} in createSongDisplayFolderAndFiles")
                    }
                }
            }
        }
    }
}

suspend fun setSpotifyVolume(volume: Int) {
    spotifyClient.player.setVolume(volume)
}

suspend fun resetSpotifyVolumeToDefault() {
    setSpotifyVolume(SpotifyConfig.defaultVolume)
}

// Local Server hosting
fun hostServer() {
    embeddedServer(CIO, port = ClipPlayerConfig.port) {
        install(WebSockets)
        install(PartialContent)
        install(AutoHeadResponse)

        routing {
            clipOverlayPage()

            webSocket("/socket") {
                val clipPlayerInstance = ClipPlayerHandler.instance ?: run {
                    close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "Clip player not setup."))
                    logger.error("Clip player not setup.")
                    return@webSocket
                }

                logger.info("Got new connection for Clip player.")

                try {
                    for (frame in incoming) {
                        send(clipPlayerInstance.popNextRandomClip())
                    }
                } finally {
                    logger.info("User disconnected.")
                }
            }

            staticFiles(
                "/video",
                File(ClipPlayerConfig.clipLocation)
            )
        }
    }.start(wait = false)
}

// Discord functions
suspend fun CommandHandlerScope.sendMessageToDiscordBot(discordMessageContent: DiscordMessageContent): TextChannel {
    val user = discordMessageContent.user
    val messageTitle = discordMessageContent.title
    val message = discordMessageContent.message

    val channel = discordClient.getChannelOf<TextChannel>(discordMessageContent.channelId, EntitySupplyStrategy.cacheWithCachingRestFallback)
        ?: error("Invalid channel ID.")

    val channelName = channel.name
    val channelId = channel.id

    logger.info("User: $user | Title: $messageTitle | Message/Link: $message | Channel Name: $channelName | Channel ID: $channelId")

    channel.createEmbed {
        title = messageTitle + channelName
        author {
            name = "Twitch user $user"
        }
        description = when (message) {
            is DiscordMessageContent.Message.FromLink -> ""
            is DiscordMessageContent.Message.FromText -> message.text
        }
        color = DiscordBotConfig.embedAccentColor
    }

    if (message is DiscordMessageContent.Message.FromLink) {
        channel.createMessage(message.link)
    }

    logger.info("Embed/Message created on Discord Channel $channelName")

    return channel
}

suspend fun sendAnnouncementMessage(messageForDiscord: String, discordClient: Kord) {
    val channel = discordClient.getChannelOf<TextChannel>(DiscordBotConfig.announcementChannelId, EntitySupplyStrategy.cacheWithCachingRestFallback)
        ?: error("Invalid channel ID.")

    val channelName = channel.name
    val channelId = channel.id

    logger.info("Discord message: $messageForDiscord | Channel Name: $channelName | Channel ID: $channelId")

    channel.createMessage(
        "$messageForDiscord\n" +
                DiscordBotConfig.announcementUsers.joinToString(" ") { "<@$it>" } +
                "\nhttps://www.twitch.tv/${TwitchBotConfig.channel}"
    )

    logger.info("Message created on Discord Channel $channelName")
}


// Spreadsheet handling
private const val GOOGLE_CREDENTIALS_FILE_PATH = "data\\tokens\\google_credentials.json"
private const val STORED_CREDENTIALS_TOKEN_FOLDER = "data\\tokens"

private fun transformLetterToIndex(input: String): String {
    val output: String
    val columnsNames = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    output = (if(input.filter { it.isLetter() } != "") {
        columnsNames.indexOf(input)
    } else {
        columnsNames[input.toInt()]
    }).toString()

    return output
}

private fun setupSheetService(): Sheets? {
    var sheetService: Sheets? = null
    for(i in 0..1) {
        sheetService = try {
            val jsonFactory = GsonFactory.getDefaultInstance()
            val clientSecrets = GoogleClientSecrets.load(jsonFactory, File(GOOGLE_CREDENTIALS_FILE_PATH).reader())
            val httpTransport = GoogleNetHttpTransport.newTrustedTransport()

            val flow: GoogleAuthorizationCodeFlow = GoogleAuthorizationCodeFlow.Builder(
                httpTransport, jsonFactory, clientSecrets, Collections.singletonList(SheetsScopes.SPREADSHEETS)
            )
                .setDataStoreFactory(FileDataStoreFactory(File(STORED_CREDENTIALS_TOKEN_FOLDER)))
                .setAccessType("offline")
                .build()

            val receiver = LocalServerReceiver.Builder().setPort(8888).build()

            Sheets.Builder(httpTransport, jsonFactory, AuthorizationCodeInstalledApp(flow, receiver).authorize("user"))
                .setApplicationName("Sheet Service")
                .build()

        } catch (e: Exception) {
            logger.error("An error occurred while setting up connection to google: ", e)
            null
        }

        if (sheetService == null) {
            logger.error("sheetService is null. Aborting...")
            return null
        }

        try {
            // dummy test to see if the credentials need to be refreshed
            sheetService.spreadsheets().values()
                .get(GoogleSpreadSheetConfig.soundAlertSpreadSheetId, "A1:A1")
                .execute()
        } catch (e: Exception) {
            logger.warn("Check for sheetService failed. Deleting token and trying again...")
            File("$STORED_CREDENTIALS_TOKEN_FOLDER\\StoredCredential").delete()
            continue
        }

        break
    }


    return sheetService
}

private fun getSoundAlertsForSpreadSheet(): List<List<String>>? {

    return try {
        val soundAlertDirectory = File(TwitchBotConfig.soundAlertDirectory)
        val existingFiles = soundAlertDirectory.listFiles()!!.filter { it.extension in TwitchBotConfig.allowedSoundFiles } as MutableList
        val lineLength = transformLetterToIndex(GoogleSpreadSheetConfig.soundAlertLastDataCell.filter { it.isLetter() }).toInt() - transformLetterToIndex(
            GoogleSpreadSheetConfig.soundAlertFirstDataCell.filter { it.isLetter() }).toInt() + 1
        val output = mutableListOf<List<String>>()

        var i = 0
        while(true) {
            val currentStartIndex = lineLength * i
            if(existingFiles.subList(currentStartIndex, existingFiles.size).size > lineLength) {
                output.add(existingFiles.subList(currentStartIndex, currentStartIndex + lineLength).map { it.nameWithoutExtension })
            } else {
                output.add(existingFiles.subList(currentStartIndex, existingFiles.size).map { it.nameWithoutExtension }.let {
                    var output2 = it
                    for (j in 0 until lineLength - it.size) {
                        output2 = output2 + ""
                    }
                    output2
                })
                break
            }
            i++
        }

        for (j in output.size..GoogleSpreadSheetConfig.soundAlertLastDataCell.filter { it.isDigit() }.toInt() - GoogleSpreadSheetConfig.soundAlertFirstDataCell.filter { it.isDigit() }.toInt()) {
            output.add(listOf<String>().let {
                var output2 = it
                for (k in 0 until lineLength) {
                    output2 = output2 + ""
                }
                output2
            })
        }
        output
    } catch (e: Exception) {
        logger.error("An error occurred while reading local files ", e)
        null
    }
}

private fun getExistingCommandsForSpreadSheet(): List<List<String>> {
    val output = mutableListOf<List<String>>()
    for(command in commands) {
        output.add(listOf(
            command.names.joinToString(" | ") { "${TwitchBotConfig.commandPrefix}${it}" },
            command.description
        ))
    }

    output.sortBy { it[0] }

    return output
}

private val spreadSheetVariables = object {
    val spreadSheetId = listOf(
        GoogleSpreadSheetConfig.soundAlertSpreadSheetId,
        GoogleSpreadSheetConfig.commandListSpreadSheetId
    )
    val sheetName = listOf(
        GoogleSpreadSheetConfig.soundAlertSheetName,
        GoogleSpreadSheetConfig.commandListSheetName
    )
    val tableRangeCells = listOf(
        "!${GoogleSpreadSheetConfig.soundAlertFirstDataCell}:${GoogleSpreadSheetConfig.soundAlertLastDataCell}",
        "!${GoogleSpreadSheetConfig.commandListFirstDataCell}:${GoogleSpreadSheetConfig.commandListLastDataCell}"
    )
    val lastUpdatedCell = listOf(
        GoogleSpreadSheetConfig.soundAlertLastUpdatedCell,
        GoogleSpreadSheetConfig.commandListLastUpdatedCell
    )
}

private enum class SpreadSheetType {
    SoundAlert, CommandList
}

private fun updateSpreadSheetList(sheetService: Sheets, localValues: List<List<String>>, spreadSheetType: SpreadSheetType) {
    val spreadSheetTypeOrdinal = spreadSheetType.ordinal

    @Suppress("UNCHECKED_CAST")
    val body: ValueRange = ValueRange()
        .setValues(localValues as List<MutableList<Any>>?)

    val tableRange = "'${spreadSheetVariables.sheetName[spreadSheetTypeOrdinal]}'${spreadSheetVariables.tableRangeCells[spreadSheetTypeOrdinal]}"

    try {
        sheetService.spreadsheets().values().update(spreadSheetVariables.spreadSheetId[spreadSheetTypeOrdinal], tableRange, body)
            .setValueInputOption("RAW")
            .execute()

        sheetService.spreadsheets().values().update(
            spreadSheetVariables.spreadSheetId[spreadSheetTypeOrdinal],
            spreadSheetVariables.sheetName[spreadSheetTypeOrdinal] + "!" + spreadSheetVariables.lastUpdatedCell[spreadSheetTypeOrdinal],
            ValueRange().setValues(
                listOf(
                    listOf(
                        Clock.System.now().toLocalDateTime(timeZone = TimeZone.currentSystemDefault())
                            .toString()
                    )
                )
            )
        )
            .setValueInputOption("RAW")
            .execute()
    } catch (e: Exception) {
        logger.error("Updating Spread Sheet ${spreadSheetType.name} failed ", e)
    }
}

fun checkAndUpdateSpreadSheets() {
    val sheetService = setupSheetService()

    if (sheetService == null) {
        logger.error("sheetService is null. Aborting...")
        return
    }
    logger.info("Connected to google spread sheet service")

    val localSoundAlerts = getSoundAlertsForSpreadSheet()
    if(localSoundAlerts == null) {
        logger.error("localSoundAlerts is null. Aborting the spread sheet update")
    } else {
        logger.info("Created list of local sound alerts")

        updateSpreadSheetList(sheetService, localSoundAlerts, SpreadSheetType.SoundAlert)

        logger.info("Updated sound alert spread sheet")
    }

    val existingCommands = getExistingCommandsForSpreadSheet()
    if(existingCommands.isEmpty()) {
        logger.error("existingCommands is empty. Aborting the spread sheet update")
    } else {
        logger.info("Created list of existing commands")

        updateSpreadSheetList(sheetService, existingCommands, SpreadSheetType.CommandList)

        logger.info("Updated command list spread sheet")
    }

    logger.info("Finished updating spread sheets")
}

// Timer
private const val TIMER_FILE_NAME = "data\\displayFiles\\timer.txt"
fun startTimer() {
    val timerFile = File(TIMER_FILE_NAME)
    if(!timerFile.exists()) {
        timerFile.createNewFile()
    }
    val endingTime = Clock.System.now() + TwitchBotConfig.timerDurationMinutes
    backgroundCoroutineScope.launch {
        while (isActive) {
            val timeLeft = endingTime - Clock.System.now()
            if(timeLeft.isNegative()) {
                break
            }
            val timeLeftFormatted = DurationFormatUtils.formatDuration(timeLeft.inWholeMilliseconds, "mm:ss", true)
            timerFile.writeText(timeLeftFormatted)
            delay(1.seconds)
        }
    }
}


// Logging
private const val LOG_DIRECTORY = "logs"

fun setupLogging() {
    Files.createDirectories(Paths.get(LOG_DIRECTORY))

    val logFileName = DateTimeFormatterBuilder()
        .appendInstant(0)
        .toFormatter()
        .format(Clock.System.now().toJavaInstant())
        .replace(':', '-')

    val logFile = Paths.get(LOG_DIRECTORY, "${logFileName}.log").toFile().also {
        if (!it.exists()) {
            it.createNewFile()
        }
    }

    System.setOut(PrintStream(MultiOutputStream(System.out, FileOutputStream(logFile))))

    logger.info("Log file '${logFile.name}' has been created.")
}

fun sendMessageToTwitchChatAndLogIt(chat: TwitchChat, message: String) {

    val parts = mutableListOf<String>()
    var current = StringBuilder()

    for (word in message.split(" ")) {
        val next = if (current.isEmpty()) word else " $word"

        if (current.length + next.length > 500) {
            parts.add(current.toString())
            current = StringBuilder(word)
        } else {
            current.append(next)
        }
    }

    if (current.isNotEmpty()) {
        parts.add(current.toString())
    }

    parts.forEach {
        chat.sendMessage(TwitchBotConfig.channel, it)
        logger.info("Sent Twitch chat message: $it")
    }
}


// UI handling
fun setAllUiSwitches(value: Boolean) {
    SwitchStateVariables.isSongRequestEnabled.value = value
    SwitchStateVariables.isSoundAlertEnabled.value = value
    SwitchStateVariables.isTtsEnabled.value = value
    SwitchStateVariables.isMemeQueueEnabled.value = value
    SwitchStateVariables.isSongCommandEnabled.value = value
    SwitchStateVariables.isSongLouderEnabled.value = value
    SwitchStateVariables.isSpotifyQueueEnabled.value = value
    SwitchStateVariables.isVoteSkipEnabled.value = value
    SwitchStateVariables.isFeedbackEnabled.value = value
    SwitchStateVariables.isSendClipEnabled.value = value
    SwitchStateVariables.isFirstEnabled.value = value
    SwitchStateVariables.isFirstLeaderboardEnabled.value = value
}


/**
 * Displays an error message in a modal dialog window.
 *
 * @param message the content of the error message
 * @param title the title of the dialog window
 */
fun showErrorMessageWindow(message: String, title: String) {
    JOptionPane.showMessageDialog(
        null,
        "$message\nCheck logs for more information",
        title,
        JOptionPane.ERROR_MESSAGE
    )
}


// General Functions
/**
 * Reads a property value from the given [Properties] object.
 *
 * If the property cannot be read because it is not existing and the flag `setPropertyIfNotExisting`
 * is set to true, the property will be created with an empty string.
 * If not, displays an error dialog and terminates the application.
 *
 * @param properties the [Properties] instance to read from
 * @param propertyName the key of the property
 * @param propertiesFileRelativePath the relative path of the properties file (used in error messages)
 * @param setPropertyIfNotExisting if true, the property is created with an empty value when it does not exist;
 * otherwise, the application logs an error and terminates.
 * @return the raw value of the property as a [String]
 */
fun getPropertyValue(
    properties: Properties, propertyName: String,
    propertiesFileRelativePath: String,
    setPropertyIfNotExisting: Boolean
): String {
    return try {
        properties.getProperty(propertyName)
    } catch (e: Exception) {
        if(setPropertyIfNotExisting) {
            val emptyString = ""
            properties.setProperty(propertyName, emptyString)
            logger.info("Created property $propertyName in file $propertiesFileRelativePath with empty value.")
            emptyString
        } else {
            logger.error(
                "Exception occurred while reading property $propertyName in file $propertiesFileRelativePath: ",
                e
            )
            showErrorMessageWindow(
                message = "Error while reading value of property ${propertyName.addQuotationMarks()} " +
                        "in file $propertiesFileRelativePath.\n" +
                        "Try running the latest version of UpdateProperties.jar " +
                        "or fix it manually by adding it to the mentioned file.",
                title = "Error while reading properties"
            )
            logger.error("test")
            exitProcess(-1)
        }
    }
}

suspend fun getVoicesFromTtsMonsterApi(chat: TwitchChat): List<TtsMonsterVoice>? {
    var voices: List<TtsMonsterVoice>? = null
    try {
        val httpClient = HttpClient(io.ktor.client.engine.cio.CIO) {
            install(Logging) {
                logger = Logger.DEFAULT
                level = LogLevel.NONE
            }

            install(ContentNegotiation) {
                json()
            }
        }

        val json = Json {
            ignoreUnknownKeys = true
        }

        val endpoint = "https://api.console.tts.monster/voices"
        val httpResponse = httpClient.post(endpoint) {
            header("Authorization", TwitchBotConfig.ttsMonsterToken)
            contentType(ContentType.Application.Json)
        }

        if (httpResponse.status != HttpStatusCode.OK) {
            sendMessageToTwitchChatAndLogIt(chat, "Something went wrong with getting the TTS voices.")
            logger.error("Error while getting TTS voices: ${httpResponse.bodyAsText()}")
            return null
        }

        voices = json.decodeFromString<TtsMonsterVoicesResponse>(httpResponse.bodyAsText()).voices
        CacheConfig.ttsVoices = voices
        logger.info("Refreshed voices cache successfully")
    } catch (e: Exception) {
        sendMessageToTwitchChatAndLogIt(chat, "Unable to get TTS voices.")
        logger.error("Unable to get TTS voices:", e)
    }

    return voices
}