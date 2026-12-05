package ai.vatio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.text.Normalizer
import java.time.Instant

/** One message in a conversation, as the visitor sees it. */
public data class VatioMessage(
    /** Server id. Negative while [isPending], because the server has not assigned one yet. */
    val id: Long,
    val role: Role,
    /** Markdown, as the agent wrote it. Render it as untrusted text. */
    val content: String,
    val createdAt: Instant? = null,
    /**
     * True for a message the visitor just sent that the server has not
     * acknowledged yet. It is shown straight away so the question is on
     * screen before the network answers.
     */
    val isPending: Boolean = false,
    /** The visitor's own files. While [isPending] their `url` is null. */
    val attachments: List<VatioAttachment> = emptyList(),
    /**
     * [content] is only a stand-in ("Image", "Audio") for a message that was
     * just a file: draw the attachment, not the word.
     */
    val isMediaLabel: Boolean = false,
    /**
     * What the agent's reply puts under its text: one link (type `url`), or
     * up to ten options to tap (type `reply`). [content] still names each one
     * as the agent wrote it, for a client that draws none: to draw them, show
     * [textWithoutButtons] and a button per entry under it, and send a reply
     * button's tap with [VatioChat.tap].
     */
    val buttons: List<VatioButton> = emptyList(),
    /**
     * A card asking the visitor to confirm what the agent is about to do for
     * them, on the reply that asked for it; null on every other message. Only
     * their tap answers it: [VatioChat.answerConfirmation].
     */
    val confirmation: VatioConfirmation? = null,
    /**
     * Cards the reply shows, two to ten, each with a picture, a title, a text
     * and a button (a link or an option). Each card's title is still a line
     * of [content], which [textWithoutButtons] leaves out.
     */
    val cards: List<VatioCard> = emptyList(),
    /** On the visitor's own message that was a tap: the option's id; null otherwise. */
    val buttonId: String? = null,
) {
    val isFromVisitor: Boolean get() = role == Role.User

    /**
     * [content] without what its buttons and cards draw, for the text above
     * them: a button's link (a link on a line of its own takes the line with
     * it, one inside a sentence leaves its words), and the lines that name an
     * option or a card. How Vatio takes them out of a WhatsApp message.
     */
    val textWithoutButtons: String
        get() {
            val linked = buttons.filter { it.isLink }.fold(content) { text, button -> withoutLink(text, button.url) }
            val titles = (buttons.filter { it.type == "reply" }.map { it.title } + cards.map { it.title })
                .filter { it.isNotBlank() }
                .mapTo(HashSet(), ::plainLine)
            if (titles.isEmpty()) return linked
            return linked.split("\n")
                .filter { line -> plainLine(line).let { it.isEmpty() || it !in titles } }
                .joinToString("\n")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
        }

    public sealed interface Role {
        public data object User : Role
        public data object Assistant : Role
        /** A role this SDK version does not know yet, passed through as sent. */
        public data class Other(val raw: String) : Role

        public companion object {
            internal fun of(raw: String): Role = when (raw) {
                "user" -> User
                "assistant" -> Assistant
                else -> Other(raw)
            }
        }
    }
}

/**
 * What a button says ([title], in the visitor's language) and does, by [type]:
 * - `url` opens [url].
 * - `reply` is an option a tool returned: [VatioChat.tap] sends it, as the
 *   visitor saying [title], and the agent gets its [id] with it.
 *   [description] is an optional line under the title.
 *
 * Skip a button whose type you do not know.
 */
public data class VatioButton(
    /** `url` or `reply`. */
    val type: String,
    /** What the button says, in the visitor's language. */
    val title: String,
    /** Where it goes, for a `url` button; empty for an option. */
    val url: String = "",
    /** What the agent gets when the visitor taps it, for a `reply` button; null for a link. */
    val id: String? = null,
    /** A line under the title, for a `reply` button that has one. */
    val description: String? = null,
) {
    /** An option to send with [VatioChat.tap]. */
    val isReply: Boolean
        get() = type == "reply" && !id.isNullOrEmpty()

    internal val isLink: Boolean
        get() = type == "url" && (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true))
}

/**
 * A card the reply shows: draw them side by side, each with its [image],
 * [title], [text] and [button]. A card without a picture is still a card.
 */
public data class VatioCard(
    val title: String,
    /** A short text under the title; null when there is none. */
    val text: String? = null,
    /** The picture's https URL; null when there is none. */
    val image: String? = null,
    /** A link to open or an option to tap ([VatioButton.isReply]); null when there is none. */
    val button: VatioButton? = null,
)

/**
 * A card asking the visitor to confirm something the agent is about to do for
 * them (book, pay, cancel), from a tool that waits for their own yes. Draw
 * [text] with Confirm and Cancel while [isOpen], and its [status] otherwise.
 * Only the visitor's tap answers it, with [VatioChat.answerConfirmation]: the
 * agent cannot, and a "yes" typed in the chat does not.
 */
public data class VatioConfirmation(
    val id: String,
    val status: Status,
    /** What it will do, in the business's own words or the tool's. */
    val text: String,
    /** When it lapses unanswered; null when it does not. */
    val expiresAt: Instant? = null,
    val answeredAt: Instant? = null,
    /**
     * What came of it, in the business's own words, once [Status.CONFIRMED];
     * null otherwise. The agent's reply about it arrives as a message either
     * way.
     */
    val message: String? = null,
) {
    /** Still takes a tap: pending, and not past [expiresAt]. */
    val isOpen: Boolean
        get() = status == Status.PENDING && (expiresAt == null || expiresAt.isAfter(Instant.now()))

    public enum class Status(internal val wire: String) {
        /** Waiting for the tap: draw Confirm and Cancel while [expiresAt] is ahead. */
        PENDING("pending"),
        /** Confirm was tapped and the call is out. */
        CONFIRMING("confirming"),
        /** Done. [message] has the business's own words, when it gave any. */
        CONFIRMED("confirmed"),
        /** Confirm was tapped and it could not be done. */
        FAILED("failed"),
        /** Cancel was tapped, or the agent called it off. */
        CANCELLED("cancelled"),
        /** Nobody tapped it in time. */
        EXPIRED("expired"),
        /** A status this SDK version does not know yet. Treat it as closed. */
        UNKNOWN("");

        internal companion object {
            fun of(wire: String?): Status = entries.firstOrNull { it != UNKNOWN && it.wire == wire } ?: UNKNOWN
        }
    }
}

private val LEFTOVER = Regex("^[\\s\\p{P}\\p{S}]*$")

// A line as Vatio compares it with an option's title: without a list's mark
// ("1.", "-", "•", an emoji), bold or a closing period, in lower case. The
// same steps as the web SDK's, with [0-9] where it has \d, because Android's
// \d also takes other scripts' digits.
private val MARK = Regex("^\\s*(?:(?:[-*•·–—]|[0-9]{1,2}[.)]|[a-z][.)])\\s+|[\\p{So}\uFE0F\u200D]+\\s*)", RegexOption.IGNORE_CASE)
private val EMPHASIS = Regex("\\*\\*|__|`")
private val CLOSING = Regex("[\\s.,;!]+$")
private val SPACES = Regex(" {2,}")

private fun plainLine(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(EMPHASIS, "")
        .replaceFirst(MARK, "")
        .trim()
        .replace(CLOSING, "")
        .replace(SPACES, " ")
        .lowercase()

private fun withoutLink(text: String, url: String): String {
    val escaped = Regex.escape(url)
    val markdown = Regex("\\[([^\\]\\n]*)\\]\\($escaped\\)")
    val lines = text.split("\n").toMutableList()
    val index = lines.indexOfFirst { markdown.containsMatchIn(it) || it.contains(url) }
    if (index == -1) return text

    val line = lines[index]
    val match = markdown.find(line)
    val kept: String? = if (match != null) {
        val rest = line.removeRange(match.range)
        if (LEFTOVER.matches(rest)) null else line.replaceRange(match.range, match.groupValues[1])
    } else {
        val rest = line.replaceFirst(Regex("$escaped\\.?"), "")
        if (LEFTOVER.matches(rest)) null else rest
    }
    if (kept == null) lines.removeAt(index) else lines[index] = kept
    return lines.joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .replace(Regex("[ \t]{2,}"), " ")
        .trim()
}

/** A file on a message. */
public data class VatioAttachment(
    val id: Long,
    val filename: String,
    val contentType: String,
    val byteSize: Long,
    val kind: Kind,
    /** Absolute and signed; loads without the chat credential. Null while the message is pending. */
    val url: String?,
) {
    public enum class Kind(internal val wire: String) {
        IMAGE("image"), AUDIO("audio"), VIDEO("video"), FILE("file");

        internal companion object {
            fun of(wire: String?): Kind = entries.firstOrNull { it.wire == wire } ?: FILE
        }
    }
}

/**
 * A file to attach to `send`: an image (JPEG, PNG, WebP, GIF, HEIC), a PDF,
 * a text file, or audio (M4A, MP3, OGG, WAV, AAC, FLAC), up to 8 MB. A voice
 * note is transcribed, and the transcript becomes the message's content.
 */
public class VatioUpload(
    public val bytes: ByteArray,
    public val filename: String,
    public val contentType: String,
) {
    internal val kind: VatioAttachment.Kind
        get() = when {
            contentType.startsWith("image/") -> VatioAttachment.Kind.IMAGE
            contentType.startsWith("audio/") -> VatioAttachment.Kind.AUDIO
            contentType.startsWith("video/") -> VatioAttachment.Kind.VIDEO
            else -> VatioAttachment.Kind.FILE
        }

    public companion object {
        public const val MAX_BYTES: Int = 8 * 1024 * 1024

        /**
         * Reads a local file, taking its type from the extension -- a
         * `MediaRecorder` .m4a, a photo saved to the cache directory.
         */
        @JvmStatic
        public fun fromFile(file: File): VatioUpload =
            VatioUpload(file.readBytes(), file.name, mimeType(file.extension))

        /**
         * Reads a `content://` URI from a picker (`PickVisualMedia`,
         * `OpenDocument`), with the name and type its provider reports.
         * Call it off the main thread: it reads the whole file.
         */
        @JvmStatic
        public fun fromUri(context: Context, uri: Uri): VatioUpload {
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment ?: "file"
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw VatioException("file_unreadable", "could not read $uri")
            return VatioUpload(bytes, name, resolver.getType(uri) ?: mimeType(name.substringAfterLast('.', "")))
        }

        private fun mimeType(extension: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase()) ?: "application/octet-stream"
    }
}

/** How a reply is delivered. Fixed when a conversation starts. */
public enum class ReplyStyle(internal val wire: String) {
    /** One complete reply, sent the moment it is ready. The default. */
    STREAM("stream"),
    /** Two or three short messages, each preceded by a typing indicator. */
    PACED("paced"),
    /** One complete reply and no typing events. */
    INSTANT("instant"),
}

/** The agent's public branding and the widget copy, set in the inbox's Web chat page. */
public data class VatioConfig(
    val workspace: String,
    val environment: String,
    val agentName: String,
    val avatarUrl: String?,
    val about: String?,
    /** `#RRGGBB`. */
    val accentColor: String?,
    val title: String?,
    val greeting: String?,
    val suggestions: List<String>,
    /**
     * `en`, `es` or `pt`: the language for your UI's own labels. The agent
     * answers in whatever language the visitor writes.
     */
    val locale: String?,
)

/** A past conversation of this visitor, as returned by [Vatio.conversations]. */
@ConsistentCopyVisibility
public data class VatioConversation internal constructor(
    val id: Long,
    /** What the visitor opened with. */
    val title: String,
    /** The last thing said. */
    val preview: String,
    val startedAt: Instant?,
    val updatedAt: Instant?,
    internal val chatToken: String,
    internal val expiresAt: Instant?,
)

/**
 * A moment to ask the visitor how it went, offered by Vatio once per
 * conversation when a request looks resolved.
 */
public data class VatioFeedback(
    /** The agent that answered, for "How did <name> do?". */
    val agentName: String,
    /** The reply the moment is attached to. */
    val messageId: Long,
    /** Set once the visitor answered. */
    val rating: Rating?,
    val submittedAt: Instant?,
    val dismissed: Boolean,
    /**
     * The agent's own words to ask with, written for this conversation; null
     * when there are none, and you ask in your own words.
     */
    val question: String? = null,
) {
    /** Still waiting for the visitor: neither rated nor dismissed. */
    val isOpen: Boolean get() = rating == null && !dismissed

    public enum class Rating(internal val wire: String) {
        GOOD("good"), NEUTRAL("neutral"), BAD("bad");

        internal companion object {
            fun of(wire: String?): Rating? = entries.firstOrNull { it.wire == wire }
        }
    }
}

public class VatioException(
    /**
     * Machine-readable: `origin_not_allowed`, `rate_limited`,
     * `no_agent_deployed`, `blank_content`, `content_too_long`, … or
     * `network_error` when the request never got an answer.
     */
    public val code: String,
    override val message: String,
    /** HTTP status, when there was a response. */
    public val status: Int? = null,
) : Exception(message) {
    override fun toString(): String = "VatioException($code: $message)"
}
