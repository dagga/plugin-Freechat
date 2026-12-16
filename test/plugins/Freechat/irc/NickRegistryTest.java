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

	/** A member named as the service does when no other member has a similar name. */
	private static ChatMember member(String idStart, String nickname) {
		String id = idStart + REST;
		return new ChatMember(id, nickname,
			DisplayNames.safeNickname(nickname) + "|" + id.substring(0, 4));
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

	@Test public void isDeterministic() {
		NickRegistry other = new NickRegistry("alice");
		String[] ids = {"LXR1", "lxr1", "LXr1", "abcd", "ABCD"};
		for(String id : ids) {
			assertEquals(registry.nickOf(member(id, "x")), other.nickOf(member(id, "x")));
		}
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
		assertEquals(prefix + start + "-2", last);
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
		// The old own nickname is free again.
		assertEquals("alice|LXR2", registry.nickOf(member("LXR2", "alice")));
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
