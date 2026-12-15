package com.watchlinefix.parser

import android.app.Notification
import android.app.Person
import android.os.Build
import android.service.notification.StatusBarNotification

/**
 * 脫離 Android 系統物件的通知快照，方便單元測試與除錯紀錄。
 */
data class NotificationSnapshot(
    val key: String,
    val packageName: String,
    val channelId: String?,
    val category: String?,
    val flags: Int,
    val title: String?,
    val text: String?,
    val subText: String?,
    val bigText: String?,
    val conversationTitle: String?,
    val personNames: List<String>,
    val actionTitles: List<String>
) {
    val isOngoing: Boolean
        get() = (flags and Notification.FLAG_ONGOING_EVENT) != 0

    fun toDebugString(): String {
        return "channel=$channelId, category=$category, ongoing=$isOngoing, flags=0x${flags.toString(16)}, " +
            "title=$title, text=$text, subText=$subText, conv=$conversationTitle, " +
            "persons=$personNames, actions=$actionTitles"
    }

    companion object {
        fun from(sbn: StatusBarNotification): NotificationSnapshot {
            val notification = sbn.notification
            val extras = notification.extras
            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim()
            val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            val convTitle = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()

            val personNames = mutableListOf<String>()
            val peopleList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras?.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras?.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST)
            }
            peopleList?.forEach { person ->
                person.name?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let(personNames::add)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val callPerson = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    extras?.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    extras?.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)
                }
                callPerson?.name?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let {
                    if (!personNames.contains(it)) personNames.add(0, it)
                }
            }

            // 保留與 notification.actions 1-to-1 索引對應，避免無標題的 icon-only Action 造成索引錯位
            val actionTitles = notification.actions
                ?.map { it.title?.toString()?.trim().orEmpty() }
                ?: emptyList()

            return NotificationSnapshot(
                key = sbn.key,
                packageName = sbn.packageName,
                channelId = notification.channelId,
                category = notification.category,
                flags = notification.flags,
                title = title,
                text = text,
                subText = subText,
                bigText = bigText,
                conversationTitle = convTitle,
                personNames = personNames,
                actionTitles = actionTitles
            )
        }
    }
}
