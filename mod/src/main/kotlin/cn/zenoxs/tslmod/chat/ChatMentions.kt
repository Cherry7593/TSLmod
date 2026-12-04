package cn.zenoxs.tslmod.chat

object ChatMentions {
    // Minecraft usernames are ASCII. Chinese prose and punctuation can touch either end.
    private fun nameChar(c: Char?) = c != null && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_')
    private fun startsToken(text: String, at: Int): Boolean {
        if (at < 0 || nameChar(text.getOrNull(at - 1))) return false
        // Also reject tagged/dashed email local parts ending in punctuation (bob+@host.net).
        var i = at - 1
        while (i >= 0 && text[i] in "+-.%") i--
        return !nameChar(text.getOrNull(i))
    }

    fun contains(text: String, self: String): Boolean {
        if (!ChatCodec.validPlayer(self)) return false
        var at = text.indexOf('@')
        while (at >= 0) {
            if (startsToken(text, at) && text.regionMatches(at + 1, self, 0, self.length, ignoreCase = true) &&
                !nameChar(text.getOrNull(at + 1 + self.length))) return true
            at = text.indexOf('@', at + 1)
        }
        return false
    }

    data class Completion(val start: Int, val names: List<String>)

    fun completion(text: String, cursor: Int, roster: List<String>?): Completion? {
        if (roster.isNullOrEmpty() || text.startsWith('/') || cursor !in 1..text.length || nameChar(text.getOrNull(cursor))) return null
        var start = cursor - 1
        while (start >= 0 && nameChar(text[start])) start--
        if (text.getOrNull(start) != '@' || !startsToken(text, start)) return null
        val prefix = text.substring(start + 1, cursor)
        val names = roster.filter { it.startsWith(prefix, ignoreCase = true) }.map { "@$it" }
        return if (names.isEmpty()) null else Completion(start, names)
    }
}
