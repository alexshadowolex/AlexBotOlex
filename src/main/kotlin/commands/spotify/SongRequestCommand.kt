package commands.spotify

import config.TwitchBotConfig
import handleSongRequestQuery
import handler.Command
import isCommandDisabled
import logger
import sendCommandDisabledMessage
import sendMessageToTwitchChatAndLogIt
import ui.SwitchStateVariables
import kotlin.time.Duration.Companion.seconds

val songRequestCommand = Command(
    names = listOf("sr", "songrequest"),
    description = "Add a spotify song to the current queue. Either provide a name or a link. The links have to be spotify song links \"open.spotify.com/tracks\"",
    handler = { arguments ->
        if(isCommandDisabled(SwitchStateVariables.isSongRequestEnabled.value, messageEvent.user.name)) {
            sendCommandDisabledMessage("Song request command", chat)
            return@Command
        }
        if (arguments.isEmpty()) {
            sendMessageToTwitchChatAndLogIt(chat, "No song given.")
            return@Command
        }

        val query = arguments.joinToString(" ").trim()

        logger.info("query: $query")

        val success = handleSongRequestQuery(chat, query)
        if (success) {
            addedCommandCoolDown = TwitchBotConfig.defaultCommandCoolDown
            addedUserCoolDown = TwitchBotConfig.defaultUserCoolDown
        } else {
            addedCommandCoolDown = 5.seconds
            addedUserCoolDown = 5.seconds
        }
    }
)