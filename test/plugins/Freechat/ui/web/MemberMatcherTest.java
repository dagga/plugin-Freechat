/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.protocol.IdentityIds;

public final class MemberMatcherTest {

	private static final String BOB1 = id("LXR1bTbd");
	private static final String BOB2 = id("LXR2bTbd");
	private static final String CAROL = id("CAR1");
	private final ChatMember bob1 = new ChatMember(BOB1, "bob", "bob|LXR1");
	private final ChatMember bob2 = new ChatMember(BOB2, "bob", "bob|LXR2");
	private final ChatMember carol = new ChatMember(CAROL, "Carol Doe", "Carol_Doe|CAR1");
	private final List<ChatMember> members = Arrays.asList(bob1, bob2, carol, bob1);

	/** @return A valid identity ID which starts with the given characters. */
	static String id(String start) {
		StringBuilder id = new StringBuilder(start);
		while(id.length() < IdentityIds.LENGTH)
			id.append('A');
		return id.toString();
	}

	@Test
	public void testByNameAsShown() {
		assertEquals(Arrays.asList(bob2), MemberMatcher.find("bob|LXR2", members));
		assertEquals(Arrays.asList(carol), MemberMatcher.find("Carol_Doe|CAR1", members));
		assertEquals(Arrays.asList(bob1), MemberMatcher.find("bob|LXR1bT", members));
		assertEquals(Collections.emptyList(), MemberMatcher.find("bob|CAR1", members));
		assertEquals(Collections.emptyList(), MemberMatcher.find("bob|", members));
	}

	@Test
	public void testByNicknameMayBeAmbiguous() {
		assertEquals(Arrays.asList(bob1, bob2), MemberMatcher.find("bob", members));
		assertEquals(Arrays.asList(carol), MemberMatcher.find("Carol Doe", members));
	}

	@Test
	public void testByStartOfID() {
		assertEquals(Arrays.asList(bob1, bob2), MemberMatcher.find("LXR", members));
		assertEquals(Arrays.asList(carol), MemberMatcher.find("CAR1", members));
		assertEquals(Collections.emptyList(), MemberMatcher.find("lxr1", members));
	}

	@Test
	public void testFullIDNeedsNoCandidate() {
		assertTrue(IdentityIds.isValid(CAROL));
		assertEquals(Arrays.asList(carol), MemberMatcher.find(CAROL, members));
		String unknown = id("UNK1");
		List<ChatMember> found = MemberMatcher.find(unknown, members);
		assertEquals(1, found.size());
		assertEquals(unknown, found.get(0).getID());
		assertNull(found.get(0).getNickname());
	}

	@Test
	public void testBidiControlsOfACopiedNameAreIgnored() {
		assertEquals(Arrays.asList(bob2), MemberMatcher.find("\u2068bob|LXR2\u2069", members));
		assertEquals(Arrays.asList(bob2), MemberMatcher.find("\u200ebob|LXR2\u202e ", members));
		assertEquals("ab", MemberMatcher.withoutBidiControls("\u2066a\u200f\u202ab\u2069"));
	}

	@Test
	public void testNicknameAsShownByItsSafeForm() {
		// "Carol Doe" shows as Carol_Doe|CAR1: either form names the member.
		assertEquals(Arrays.asList(carol), MemberMatcher.find("Carol_Doe|CAR", members));
		assertEquals(Arrays.asList(carol), MemberMatcher.find("Carol_Doe", members));
		assertEquals(Collections.emptyList(), MemberMatcher.find("Carol Doe|CAR", members));
	}
}
