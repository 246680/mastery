package cn.mastery.study

internal const val NAME_LIMIT = 64
internal const val INVITE_LIMIT = 128
internal const val PASSWORD_LIMIT = 256
internal const val PASSWORD_RULE = "密码至少含 8 个非空白字符，总长度不超过 256 个字符"
internal fun String.characters() = codePointCount(0, length)
internal fun passwordError(value: String): String =
    if (value.characters() > PASSWORD_LIMIT || value.filterNot { it.isWhitespace() || it == '\u0085' }.characters() < 8) PASSWORD_RULE else ""
internal fun nicknameError(value: String) = if (value.trim().characters() > 24) "昵称最多 24 个字符" else ""

internal fun quizFeedback(changed:Boolean, count:Int, error:String?=null) = when {
    error!=null -> "刷新失败，$error"
    changed -> "已更新，待答 $count 道题"
    else -> "题库已是最新"
}

internal fun similarGoal(first:String, second:String):Boolean {
    fun normalize(s:String)=s.lowercase().filter(Char::isLetterOrDigit)
        .replace("大学英语四级","英语四级").replace("cet4","英语四级")
        .replace("大学英语六级","英语六级").replace("cet6","英语六级")
    val a=normalize(first)
    val b=normalize(second)
    if(a.isEmpty() || b.isEmpty()) return false
    if(a==b) return true
    if(minOf(a.length,b.length)<4) return false
    if(a.contains(b) || b.contains(a)) return true
    val x=a.windowed(2).toSet()
    val y=b.windowed(2).toSet()
    return 2.0*x.intersect(y).size/(x.size+y.size)>=0.76
}
