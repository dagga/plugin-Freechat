/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

public final class DisplayNamesTest {

	private static final String ALICE = "LXR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	/** An impostor whose ID starts like Alice's. */
	private static final String FAKE = "LXR1bTzzCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String BOB = "BOB1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";

	private final DisplayNames names = new DisplayNames();

	@Test public void namesAMemberWithFourCharactersOfItsID() {
		assertEquals("{" + ALICE + "=alice|LXR1}", names.put(ALICE, "alice").toString());
		assertEquals("alice|LXR1", names.get(ALICE));
		names.put(BOB, null);
		assertEquals("?|BOB1", names.get(BOB));
	}

	@Test public void lengthensBothNamesWhenAnImpostorComes() {
		names.put(ALICE, "alice");
		Map<String, String> changed = names.put(FAKE, "alice");
		assertEquals("alice|LXR1bTb", names.get(ALICE));
		assertEquals("alice|LXR1bTz", names.get(FAKE));
		assertEquals(2, changed.size());
		// Once the impostor is gone, Alice gets her short name back.
		assertEquals("{" + ALICE + "=alice|LXR1}", names.remove(FAKE).toString());
	}

	@Test public void differentNicknamesKeepShortNames() {
		names.put(ALICE, "alice");
		names.put(FAKE, "mallory");
		assertEquals("alice|LXR1", names.get(ALICE));
		assertEquals("mallory|LXR1", names.get(FAKE));
	}

	@Test public void aNicknameCannotForgeTheIDPart() {
		names.put(FAKE, "alice|LXR1");
		assertEquals("alice_LXR1|LXR1", names.get(FAKE));
	}

	@Test public void makesNicknamesSafe() {
		assertEquals("a_b_c_d", DisplayNames.safeNickname("a b\tc‮d"));
		assertEquals("?", DisplayNames.safeNickname(""));
		assertEquals(DisplayNames.MAX_NICKNAME_CHARS,
			DisplayNames.safeNickname("0123456789012345678901234567890123456789").length());
		String emoji = DisplayNames.safeNickname("😀x");
		assertTrue(emoji, emoji.equals("😀x"));
		assertEquals("_", DisplayNames.safeNickname("\ud83d"));
	}

	@Test public void aRenameGivesOnlyTheChangedNames() {
		names.put(ALICE, "alice");
		names.put(BOB, "bob");
		assertEquals("{" + BOB + "=robert|BOB1}", names.put(BOB, "robert").toString());
		assertTrue(names.put(BOB, "robert").isEmpty());
	}
}
