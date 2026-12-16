/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

import org.junit.Test;

public final class DisplayNamesTest {

	private static final String ALICE = "LXR1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	/** An impostor whose ID starts like Alice's: the first 6 characters. */
	private static final String FAKE = "LXR1bTzzCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private static final String BOB = "BOB1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";

	private final DisplayNames names = new DisplayNames();

	/** The ID part of a name to show. */
	private static String idPart(String name) {
		return name.substring(name.lastIndexOf('|') + 1);
	}

	/** Neither ID part, as it is seen, could be taken for the start of the other's ID. */
	private void assertToldApart(String id, String other) {
		String part = DisplayNames.fold(idPart(names.get(id)));
		String otherPart = DisplayNames.fold(idPart(names.get(other)));
		assertFalse(names.get(id), DisplayNames.fold(other).startsWith(part));
		assertFalse(names.get(other), DisplayNames.fold(id).startsWith(otherPart));
	}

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
	}

	@Test public void theIDPartIsUniqueWhateverTheNicknames() {
		names.put(ALICE, "alice");
		names.put(FAKE, "mallory");
		assertEquals("alice|LXR1bTb", names.get(ALICE));
		assertEquals("mallory|LXR1bTz", names.get(FAKE));
	}

	@Test public void anInvisibleCharacterAfterTheNicknameDoesNotHelp() {
		names.put(ALICE, "alice");
		names.put(FAKE, "alice️");
		assertEquals("alice_|LXR1bTz", names.get(FAKE));
		assertToldApart(ALICE, FAKE);
		assertEquals("alice_", DisplayNames.safeNickname("aliceㅤ"));
	}

	@Test public void aLookAlikeLetterInTheNicknameDoesNotHelp() {
		names.put(ALICE, "alice");
		names.put(FAKE, "аlice"); // Cyrillic a
		assertEquals("alice|LXR1bTb", names.get(ALICE));
		assertEquals("аlice|LXR1bTz", names.get(FAKE));
		assertToldApart(ALICE, FAKE);
	}

	@Test public void theCaseOfTheIDDoesNotHelp() {
		String lower = "lxr1bTzzCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
		names.put(ALICE, "alice");
		names.put(lower, "alice");
		assertEquals("alice|LXR1bTb", names.get(ALICE));
		assertEquals("alice|lxr1bTz", names.get(lower));
		assertFalse(names.get(ALICE).equalsIgnoreCase(names.get(lower)));
		assertToldApart(ALICE, lower);
	}

	@Test public void lookAlikeCharactersInTheIDDoNotHelp() {
		String ell = "LXRlbTzzCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
		names.put(ALICE, "alice");
		names.put(ell, "alice");
		assertEquals("alice|LXRlbTz", names.get(ell));
		assertToldApart(ALICE, ell);
		String zero = "B0B1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oB";
		names.put(BOB, "bob");
		names.put(zero, "bob");
		// Equal but for the last character once folded: the whole IDs are needed.
		assertEquals("bob|" + BOB, names.get(BOB));
		assertEquals("bob|" + zero, names.get(zero));
	}

	@Test public void idsWhichLookTheSameShowInFull() {
		String twin = "LXRlbTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3OA";
		names.put(ALICE, "alice");
		Map<String, String> changed = names.put(twin, "alice");
		assertEquals("alice|" + ALICE, names.get(ALICE));
		assertEquals("alice|" + twin, names.get(twin));
		assertEquals(2, changed.size());
		String triplet = "lxr1bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq30A";
		assertEquals("{" + triplet + "=alice|" + triplet + "}",
			names.put(triplet, "alice").toString());
	}

	@Test public void lengthensTheNeighbourOnEitherSide() {
		String a = "ABCDEFGHAAAAAAAAAAAA";
		String c = "ABCDEFGHZZZZZZZZZZZZ";
		String far = "ABCDXXXXXXXXXXXXXXXX";
		names.put(a, null);
		names.put(c, null);
		names.put(far, null);
		assertEquals("?|ABCDEFGHA", names.get(a));
		assertEquals("?|ABCDEFGHZ", names.get(c));
		assertEquals("?|ABCDX", names.get(far));
		// Next to a: a is lengthened, c is not.
		String b = "ABCDEFGHAAAAAMMMMMMM";
		Map<String, String> changed = names.put(b, null);
		assertEquals("?|ABCDEFGHAAAAAA", names.get(a));
		assertEquals("?|ABCDEFGHAAAAAM", names.get(b));
		assertEquals(2, changed.size());
		// Next to c, from below: c is lengthened, b is not.
		String d = "ABCDEFGHZZZZYYYYYYYY";
		changed = names.put(d, null);
		assertEquals("?|ABCDEFGHZZZZZ", names.get(c));
		assertEquals("?|ABCDEFGHZZZZY", names.get(d));
		assertEquals(2, changed.size());
		assertEquals("?|ABCDEFGHAAAAAM", names.get(b));
		assertEquals("?|ABCDX", names.get(far));
	}

	@Test public void namesNeverGetShorter() {
		names.put(ALICE, "alice");
		names.put(FAKE, "mallory");
		assertEquals("{" + ALICE + "=alicia|LXR1bTb}", names.put(ALICE, "alicia").toString());
		names.put(FAKE, "eve");
		names.put(BOB, "bob");
		assertEquals("alicia|LXR1bTb", names.get(ALICE));
		assertEquals("eve|LXR1bTz", names.get(FAKE));
	}

	@Test public void aNicknameCannotForgeTheIDPart() {
		names.put(FAKE, "alice|LXR1");
		assertEquals("alice_LXR1|LXR1", names.get(FAKE));
	}

	@Test public void makesNicknamesSafe() {
		assertEquals("a_b_c_d", DisplayNames.safeNickname("a b\tc‮d"));
		assertEquals("?", DisplayNames.safeNickname(""));
		assertEquals("?", DisplayNames.safeNickname(null));
		assertEquals(DisplayNames.MAX_NICKNAME_CHARS,
			DisplayNames.safeNickname("0123456789012345678901234567890123456789").length());
		String emoji = DisplayNames.safeNickname("😀x");
		assertEquals("😀x", emoji);
		assertEquals("_", DisplayNames.safeNickname("\ud83d"));
		// Hidden or invisible characters.
		assertEquals("a_b_c_d_e_f_g", DisplayNames.safeNickname(
			"a︀b󠄀cᅟdᅠeﾠf⠀g"));
		assertEquals("a_b_c_d", DisplayNames.safeNickname("a​bc͸d"));
	}

	@Test public void countsTheNicknameInCodePoints() {
		StringBuilder emojis = new StringBuilder();
		for(int i = 0; i < 40; i++)
			emojis.append("😀");
		String safe = DisplayNames.safeNickname(emojis.toString());
		assertEquals(DisplayNames.MAX_NICKNAME_CHARS, safe.codePointCount(0, safe.length()));
	}

	@Test public void aRenameGivesOnlyTheChangedNames() {
		names.put(ALICE, "alice");
		names.put(BOB, "bob");
		assertEquals("{" + BOB + "=robert|BOB1}", names.put(BOB, "robert").toString());
		assertTrue(names.put(BOB, "robert").isEmpty());
		assertTrue(names.put(BOB, "robertㅤ").containsKey(BOB));
	}

	@Test public void namesManyMembersQuickly() {
		String digits = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789~-";
		Random random = new Random(1);
		List<String> ids = new ArrayList<String>();
		for(int i = 0; i < 20000; i++) {
			StringBuilder id = new StringBuilder();
			for(int j = 0; j < 43; j++)
				id.append(digits.charAt(random.nextInt(digits.length())));
			ids.add(id.toString());
		}
		long start = System.nanoTime();
		for(String id : ids)
			names.put(id, null);
		long millis = (System.nanoTime() - start) / 1000000;
		assertTrue("Took " + millis + " ms", millis < 1000);
		// Every ID part, as it is seen, is the start of only its own ID.
		TreeSet<String> folded = new TreeSet<String>();
		for(String id : ids)
			folded.add(DisplayNames.fold(id));
		assertEquals(ids.size(), folded.size());
		for(String id : ids) {
			String part = DisplayNames.fold(idPart(names.get(id)));
			String next = folded.higher(DisplayNames.fold(id));
			assertTrue(names.get(id), DisplayNames.fold(id).startsWith(part));
			assertFalse(names.get(id), next != null && next.startsWith(part));
			String previous = folded.lower(DisplayNames.fold(id));
			assertFalse(names.get(id), previous != null && previous.startsWith(part));
		}
	}
}
