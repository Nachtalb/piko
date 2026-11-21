package app.morphe.extension.newx.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.Set;

public final class AutoLikeDownloadsTest {
    @Test
    public void unpatchedBuildTracksNothing() {
        Object postContext = new Object();
        AutoLikeDownloads.track(postContext, new Object());

        assertNull(AutoLikeDownloads.takePending(postContext));
    }

    @Test
    public void likedPostIsRecognized() {
        assertTrue(AutoLikeDownloads.hasUnlike(List.of(action("Reply"), action("Unfavorite"))));
        assertFalse(AutoLikeDownloads.hasUnlike(List.of(action("Reply"), action("Favorite"))));
        assertFalse(AutoLikeDownloads.hasUnlike(null));
    }

    @Test
    public void accountsAreToggledIndependently() {
        Set<String> disabled = AutoLikeDownloads.withAccount(Set.of("1"), "2", true);
        assertEquals(Set.of("1", "2"), disabled);
        assertEquals(Set.of("2"), AutoLikeDownloads.withAccount(disabled, "1", false));
    }

    private static Object action(String name) {
        return new Object() {
            @Override
            public String toString() {
                return "InlineActionEntry(actionType=" + name + ", isEnabled=true)";
            }
        };
    }
}
