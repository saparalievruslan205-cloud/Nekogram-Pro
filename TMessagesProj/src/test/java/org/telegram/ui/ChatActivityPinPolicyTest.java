package org.telegram.ui;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ChatActivityPinPolicyTest {

    @Test
    public void savedMessagesNeverPinsOneSide() {
        assertFalse(ChatActivity.shouldPinOneSide(true, false));
        assertFalse(ChatActivity.shouldPinOneSide(true, true));
    }

    @Test
    public void privateChatHonorsAlsoForOtherFlag() {
        assertTrue(ChatActivity.shouldPinOneSide(false, false));
        assertFalse(ChatActivity.shouldPinOneSide(false, true));
    }
}
