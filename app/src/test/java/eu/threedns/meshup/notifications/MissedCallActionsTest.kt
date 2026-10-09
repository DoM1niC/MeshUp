package eu.threedns.meshup.notifications

import eu.threedns.meshup.notifications.MissedCallActions.Button
import eu.threedns.meshup.notifications.MissedCallActions.CallBack
import eu.threedns.meshup.notifications.MissedCallActions.Launch
import org.junit.Assert.assertEquals
import org.junit.Test

/** Knöpfe „Anrufen“/„Nachricht“ der Benachrichtigung eines verpassten Anrufs und was „Anrufen“ dann tut. */
class MissedCallActionsTest {
    @Test
    fun meshUpCallsGetCallAndMessage() {
        assertEquals(listOf(Button.CALL, Button.MESSAGE), MissedCallActions.buttons(network = false))
    }

    @Test
    fun networkCallsOnlyGetMessage() {
        // WhatsApp über die Bridge, ohne Anrufe über die Bridge (kein call.v2, Chat ohne Fähigkeit „call“): nur „Nachricht“.
        assertEquals(listOf(Button.MESSAGE), MissedCallActions.buttons(network = true))
        assertEquals(listOf(Button.MESSAGE), MissedCallActions.buttons(network = true, blocked = false, callable = true))
    }

    @Test
    fun networkCallsGetCallWhenTheChatIsCallable() {
        // Stufe 3: „Anrufen“ ruft über die Bridge zurück – auch ohne MeshUp-Schlüssel (der Netz-Chat ist eine x:-ID).
        assertEquals(listOf(Button.CALL, Button.MESSAGE), MissedCallActions.buttons(network = true, callable = false, netCallable = true))
        assertEquals(listOf(Button.MESSAGE), MissedCallActions.buttons(network = true, blocked = true, callable = false, netCallable = true))
        // Für MeshUp-Anrufe ändert der Schalter nichts.
        assertEquals(listOf(Button.MESSAGE), MissedCallActions.buttons(network = false, callable = false, netCallable = true))
    }

    @Test
    fun blockedOrUncallableOnlyGetMessage() {
        assertEquals(listOf(Button.MESSAGE), MissedCallActions.buttons(network = false, blocked = true))
        assertEquals(listOf(Button.MESSAGE), MissedCallActions.buttons(network = false, callable = false))
    }

    @Test
    fun callBackKeepsTheKindOfTheMissedCall() {
        // Wie WhatsApp: verpasster Videoanruf → Video, sonst Sprache.
        assertEquals(CallBack.Call(video = true), MissedCallActions.callBack(group = false, video = true))
        assertEquals(CallBack.Call(video = false), MissedCallActions.callBack(group = false, video = false))
    }

    @Test
    fun groupCallBackJoinsOngoingCallOtherwiseStartsANewOne() {
        assertEquals(CallBack.Join, MissedCallActions.callBack(group = true, video = false, ongoingGroupCall = true))
        assertEquals(CallBack.Join, MissedCallActions.callBack(group = true, video = true, ongoingGroupCall = true))
        assertEquals(CallBack.StartGroup, MissedCallActions.callBack(group = true, video = false, ongoingGroupCall = false))
    }

    @Test
    fun groupCallBackNeedsMembership() {
        // Gruppe verlassen, gelöscht oder nur mit Pseudonym dort: kein Anruf, auch wenn dort noch einer läuft.
        assertEquals(CallBack.NotInGroup, MissedCallActions.callBack(group = true, video = false, groupMember = false))
        assertEquals(CallBack.NotInGroup, MissedCallActions.callBack(group = true, video = false, groupMember = false, ongoingGroupCall = true))
        // Bei Einzelanrufen zählt die Mitgliedschaft nicht.
        assertEquals(CallBack.Call(video = false), MissedCallActions.callBack(group = false, video = false, groupMember = false))
    }

    @Test
    fun blockedContactIsNotCalled() {
        assertEquals(CallBack.Blocked, MissedCallActions.callBack(group = false, video = true, blocked = true))
        // „blockiert“ gilt nur für Einzelanrufe – in Gruppen geht es um die Mitgliedschaft.
        assertEquals(CallBack.StartGroup, MissedCallActions.callBack(group = true, video = false, blocked = true))
    }

    @Test
    fun busyWinsOverEverything() {
        assertEquals(CallBack.Busy, MissedCallActions.callBack(group = false, video = false, inCall = true))
        assertEquals(CallBack.Busy, MissedCallActions.callBack(group = false, video = false, inCall = true, blocked = true))
        assertEquals(CallBack.Busy, MissedCallActions.callBack(group = true, video = false, inCall = true, ongoingGroupCall = true))
    }

    @Test
    fun onlyTheOwnNotificationTriggersACall() {
        // MainActivity ist exportiert: Dieselbe Aktion von einer fremden App öffnet höchstens den Chat – kein Anruf,
        // die Benachrichtigung bleibt.
        assertEquals(Launch.OPEN_CHAT_ONLY, MissedCallActions.launch(callButton = true, fromNotification = false, fromHistory = false))
        assertEquals(Launch.OPEN_CHAT_ONLY, MissedCallActions.launch(callButton = false, fromNotification = false, fromHistory = false))
        assertEquals(Launch.OPEN_CHAT_ONLY, MissedCallActions.launch(callButton = true, fromNotification = false, fromHistory = true))
        // Über den Alias der eigenen Benachrichtigung.
        assertEquals(Launch.CALL_BACK, MissedCallActions.launch(callButton = true, fromNotification = true, fromHistory = false))
        assertEquals(Launch.MESSAGE, MissedCallActions.launch(callButton = false, fromNotification = true, fromHistory = false))
    }

    @Test
    fun reopeningFromRecentsDoesNotCallAgain() {
        assertEquals(Launch.MESSAGE, MissedCallActions.launch(callButton = true, fromNotification = true, fromHistory = true))
        assertEquals(Launch.MESSAGE, MissedCallActions.launch(callButton = false, fromNotification = true, fromHistory = true))
    }

    @Test
    fun requestCodesAreUniquePerNotificationAndButton() {
        val indexes = listOf(0, 1, 2, 0x7fff, 0xfffe, 0xffff)
        val codes = indexes.flatMap { i -> Button.entries.map { MissedCallActions.requestCode(i, it) } }
        assertEquals("doppelte Anfrage-Codes", codes.size, codes.toSet().size)
        // Gleiche Benachrichtigung, gleicher Knopf → gleicher Code: Ein neuer verpasster Anruf frischt den Knopf auf.
        assertEquals(MissedCallActions.requestCode(5, Button.CALL), MissedCallActions.requestCode(5, Button.CALL))
    }
}
