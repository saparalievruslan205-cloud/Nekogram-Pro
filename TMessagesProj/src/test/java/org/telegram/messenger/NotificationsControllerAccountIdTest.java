package org.telegram.messenger;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NotificationsControllerAccountIdTest {

    private static final Set<Integer> RESERVED_SERVICE_NOTIFICATION_IDS = new HashSet<>(Arrays.asList(
            4,       // VideoEncodingService
            5,       // ImportingService / MusicPlayerService
            6,       // LocationSharingService
            33,      // StoryUploadingService
            201,     // VoIPService ongoing call
            202,     // VoIPService incoming call
            203,     // VoIPService incoming call prenotification
            301,     // FilesMigrationService
            0x4E5801 // NotificationsService
    ));

    @Test
    public void firstThreeAccountsKeepLegacyIds() {
        assertEquals(1, NotificationsController.AccountNotificationIds.forAccount(0));
        assertEquals(2, NotificationsController.AccountNotificationIds.forAccount(1));
        assertEquals(3, NotificationsController.AccountNotificationIds.forAccount(2));
    }

    @Test
    public void allTwentyAccountIdsAreUniqueAndCollisionFree() {
        Set<Integer> seen = new HashSet<>();
        for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
            int id = NotificationsController.AccountNotificationIds.forAccount(account);
            assertTrue("Duplicate notification ID " + id + " for account " + account, seen.add(id));
            assertFalse("Notification ID " + id + " for account " + account + " collides with service ID",
                    RESERVED_SERVICE_NOTIFICATION_IDS.contains(id));
        }
        assertEquals(UserConfig.MAX_ACCOUNT_COUNT, seen.size());
    }
}
