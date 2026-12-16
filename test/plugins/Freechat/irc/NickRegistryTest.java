/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.irc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import plugins.Freechat.chat.ChatMember;
import plugins.Freechat.chat.DisplayNames;

public final class NickRegistryTest {

	private static final String REST = "bTbdCKsfTxzV5uXH9gNEXQbJTkT9gBhJRF1jq3oA";
	private final NickRegistry registry = new NickRegistry("alice");

	/**
	 * A member with a synthetic display name: always 4 characters of its ID, as the service
	 * gives when no other member has a similar ID. The service would lengthen the names of the
	 * colliding members which most tests here make: they exercise the registry's safety net.
	 * See {@link #named} for members named by the real {@link DisplayNames}.
	 */
	private static ChatMember member(String idStart, String nickname) {
		String id = idStart + REST;
		return new ChatMember(id, nickname,
			DisplayNames.safeNickname(nickname) + "|" + id.substring(0, 4));
	}

	/** Members named together by the service's {@link DisplayNames}, as it names them. */
	private static ChatMember[] named(String[] ids, String[] nicknames) {
		DisplayNames names = new DisplayNames();
		for(int i = 0; i < ids.length; i++)
			names.put(ids[i], nicknames[i]);
		ChatMember[] members = new ChatMember[ids.length];
		for(int i = 0; i < ids.length; i++)
			members[i] = new ChatMember(ids[i], nicknames[i], names.get(ids[i]));
		return members;
	}

	@Test public void realDisplayNamesNeverCollide() {
		// The service lengthens IDs which differ only by case or by look-alike characters.
		// Here they are alike for 5 characters once folded, then differ.
		String rest = REST.substring(2);
		ChatMember[] members = named(new String[] {"LXR1bT" + rest, "lxr1bX" + rest,
			"LXRlbY" + rest}, new String[] {"bob", "bob", "Bob"});
		assertEquals("bob|LXR1bT", members[0].getDisplayName());
		assertEquals("bob|lxr1bX", members[1].getDisplayName());
		for(ChatMember member : members)
			assertEquals(IrcNicks.nickname(member), registry.nickOf(member));
	}

	@Test public void neverShowsLessOfTheIdThanTheDisplayName() {
		ChatMember[] members = named(new String[] {"LXR1a" + REST, "LXR1b" + REST},
			new String[] {"bob", "bob"});
		assertEquals("bob|LXR1a", members[0].getDisplayName());
		NickRegistry own = new NickRegistry("bob|LXR1a");
		// Taken by the client: one more character, not the shorter "bob|LXR1".
		assertEquals("bob|LXR1ab", own.nickOf(members[0]));
		assertEquals("bob|LXR1b", own.nickOf(members[1]));
	}

	@Test public void givesEachMemberItsDisplayName() {
		ChatMember bob = member("LXR1", "bob");
		assertEquals("bob|LXR1", registry.nickOf(bob));
		assertEquals("bob|LXR1", registry.nickOf(bob));
		assertSame(bob, registry.getMember("BOB|lxr1"));
		assertSame(bob, registry.getMemberByID(bob.getID()));
		assertNull(registry.getMember("carol|LXR1"));
		assertNull(registry.getMemberByID("unknown"));
	}

	@Test public void addsMoreOfTheIdOnACaseCollision() {
		ChatMember first = member("LXR1", "bob");
		ChatMember second = member("lxr1", "bob");
		ChatMember third = member("LxR1", "Bob");
		assertEquals("bob|LXR1", registry.nickOf(first));
		assertEquals("bob|lxr1b", registry.nickOf(second));
		assertEquals("Bob|LxR1bT", registry.nickOf(third));
		assertSame(second, registry.getMember("bob|LXR1B"));
		// Asked again, each keeps its nickname.
		assertEquals("bob|lxr1b", registry.nickOf(second));
	}

	@Test public void addsMoreOfTheIdWhenReplacedCharactersCollide() {
		assertEquals("a_b|LXR1", registry.nickOf(member("LXR1", "a_b")));
		// Another identity whose ID starts with the same 4 characters.
		assertEquals("a_b|LXR1x", registry.nickOf(member("LXR1x", "a!b")));
		assertEquals("caf_|LXR1", registry.nickOf(member("LXR1y", "caf\u0416")));
	}

	@Test public void theFirstMemberMetKeepsThePlainNickname() {
		ChatMember upper = member("LXR1", "x");
		ChatMember lower = member("lxr1", "x");
		assertEquals("x|LXR1", registry.nickOf(upper));
		assertEquals("x|lxr1b", registry.nickOf(lower));
		NickRegistry other = new NickRegistry("alice");
		assertEquals("x|lxr1", other.nickOf(lower));
		assertEquals("x|LXR1b", other.nickOf(upper));
	}

	@Test public void addsACounterOnceTheLongestIdPartCollides() {
		// IDs which start alike for longer than any nickname shows, as an attacker could make.
		String longName = IrcNicksTest.repeat('n', 60);
		String start = "ABCDEFGHIJKLMNOP";
		String prefix = IrcNicksTest.repeat('n', IrcNicks.MAX_NICKNAME_PART) + "|";
		for(int i = 0; i <= IrcNicks.MAX_SUFFIX_PART - 4; i++) {
			String nick = registry.nickOf(member(start + (char)('a' + i), longName));
			assertEquals(prefix + start.substring(0, 4 + i), nick);
		}
		String last = registry.nickOf(member(start + "z", longName));
		assertEquals(prefix + start + "[2]", last);
		assertTrue(IrcNicks.isValid(last));
		assertTrue(last.length() <= IrcNicks.MAX_LENGTH);
	}

	@Test public void foldsTheCaseOfTheIdPart() {
		assertEquals("x|ABCD", registry.nickOf(member("ABCDEF", "x")));
		assertEquals("x|abcde", registry.nickOf(member("abcdef", "x")));
		assertEquals("x|aBCDEF", registry.nickOf(member("aBCDEF", "x")));
	}

	@Test public void givesWayToTheOwnNickname() {
		NickRegistry own = new NickRegistry("bob|LXR1");
		assertEquals("bob|LXR1b", own.nickOf(member("LXR1", "bob")));
		assertTrue(own.isOwnNick("BOB|lxr1"));
		assertFalse(own.isOwnNick("bob|LXR1b"));
		assertNull(own.getMember("bob|LXR1"));
	}

	@Test public void refusesAnOwnNicknameWhichAMemberHas() {
		registry.nickOf(member("LXR1", "bob"));
		assertFalse(registry.setOwnNick("Bob|lxr1"));
		assertEquals("alice", registry.getOwnNick());
		assertTrue(registry.setOwnNick("Alice2"));
		assertEquals("Alice2", registry.getOwnNick());
		assertTrue(registry.isOwnNick("alice2"));
	}

	@Test public void freesTheOldOwnNickname() {
		NickRegistry own = new NickRegistry("bob|LXR1");
		assertTrue(own.setOwnNick("carol"));
		assertEquals("bob|LXR1", own.nickOf(member("LXR1", "bob")));
	}

	@Test(expected = IllegalArgumentException.class)
	public void refusesAnInvalidOwnNickname() {
		registry.setOwnNick("9lives");
	}

	@Test(expected = IllegalArgumentException.class)
	public void refusesAnInvalidFirstOwnNickname() {
		new NickRegistry("a b");
	}

	@Test public void renamesAMember() {
		ChatMember unknown = member("LXR1", null);
		assertEquals("_|LXR1", registry.nickOf(unknown));
		ChatMember named = member("LXR1", "bob");
		assertEquals("bob|LXR1", registry.rename(named));
		assertEquals("bob|LXR1", registry.nickOf(unknown)); // By ID
		assertSame(named, registry.getMember("bob|LXR1"));
		assertNull(registry.getMember("_|LXR1"));
		// The old nickname is free for another member.
		assertEquals("_|LXR2", registry.nickOf(member("LXR2", null)));
	}

	@Test public void renameKeepsTheNicknameIfNothingChanged() {
		ChatMember bob = member("LXR1", "bob");
		registry.nickOf(bob);
		assertEquals("bob|lxr1b", registry.nickOf(member("lxr1", "bob")));
		assertEquals("bob|lxr1b", registry.rename(member("lxr1", "bob")));
	}

	@Test public void renameOfAnUnknownMemberAddsIt() {
		assertEquals("bob|LXR1", registry.rename(member("LXR1", "bob")));
		assertEquals("bob|LXR1", registry.nickOf(member("LXR1", "bob")));
	}
}
