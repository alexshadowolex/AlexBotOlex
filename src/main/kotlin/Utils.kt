
import com.adamratzman.spotify.models.Track
import dev.kord.common.entity.Snowflake
import kotlinx.serialization.Serializable
import java.io.OutputStream

class MultiOutputStream(private vararg val streams: OutputStream) : OutputStream() {
    override fun close() = streams.forEach(OutputStream::close)
    override fun flush() = streams.forEach(OutputStream::flush)

    override fun write(b: Int) = streams.forEach {
        it.write(b)
    }

    override fun write(b: ByteArray) = streams.forEach {
        it.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) = streams.forEach {
        it.write(b, off, len)
    }
}

data class DiscordMessageContent (
    val message: Message,
    val title: String,
    val user: String,
    val channelId: Snowflake
) {
    sealed interface Message {
        data class FromText(val text: String) : Message
        data class FromLink(val link: String) : Message
    }
}

fun String.pluralForm(number: Int) = when {
    number == 1 -> this
    endsWith("y") -> "${substringBeforeLast("y")}ies"
    equals("is") -> "are"
    else -> "${this}s"
}

/**
 * Wraps the string in quotation marks if it is not empty.
 *
 * Empty strings are returned unchanged.
 *
 * @receiver the original string
 * @return the quoted string, or the original string if empty
 */
fun String.addQuotationMarks() =
    if(this.isNotEmpty()) {
        "\"$this\""
    } else {
        this
    }

/**
 * Simplified representation of Spotify's playback state response.
 *
 * This model only includes the playback status flag.
 *
 * @property is_playing indicates whether playback is currently active
 */
@Serializable
data class SimplifiedSpotifyPlaybackResponse(
    val is_playing: Boolean
)

/**
 * Represents the result of a song request operation.
 *
 * @property track the resolved Spotify track, or null if resolution failed
 * @property songRequestResultExplanation a human-readable explanation of the result
 */
data class SongRequestResult(
    val track: Track?,
    val songRequestResultExplanation: String
)