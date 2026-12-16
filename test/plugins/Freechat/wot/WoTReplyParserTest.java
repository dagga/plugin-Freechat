/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.wot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import freenet.clients.fcp.FCPPluginMessage;
import freenet.keys.FreenetURI;
import freenet.support.SimpleFieldSet;
import plugins.Freechat.wot.WoTReplies.FakeIdentity;
import plugins.Freechat.wot.WoTReplies.FakeScore;

public final class WoTReplyParserTest {

	static final String ALICE_ID = "egaZBiTrPGsiLVBJGT91MOX5jtC6pFIDFDyjt3FcsRI";
	static final String BOB_ID = "ODPdi3keT5hHhgmHGPUQF--BZalSVgGHJ0V5Kv-QGeU";
	static final String CAROL_ID = "2Mz6qgEZiU~KEzAXDk7V2qg7zYJ3xBJNseGSM2gpZDg";
	static final String DAVE_ID = "6~ZDYdvAgMoUfG6M5Kwi7SQqyS-gTcyFeaNN1Pf3FvY";

	/** An own identity with the context Freechat. */
	static FakeIdentity alice() {
		FakeIdentity alice = new FakeIdentity(ALICE_ID, "alice", requestURI(ALICE_ID, 3),
			"USK@" + "AJ4yCv3fQ1~2vHhrBqC8yGBPh3j8b6CwcDqZ8EJp~5Yg" + ","
				+ "GDQlSg9ncBBF8XIS-cXYb-LM9JxE3OiSydyOaZgCS4k,AQECAAE/WebOfTrust/3",
			"Introduction", "Freechat");
		alice.properties.put("IntroductionPuzzleCount", "10");
		return alice;
	}

	/** An own identity without the context Freechat. */
	static FakeIdentity bob() {
		return new FakeIdentity(BOB_ID, "bob", requestURI(BOB_ID, 0),
			"USK@" + "XgGx7mNqhfKk2ZzT0c9w5Hj1C1v4u7m4y6f3T0Q8eQwA" + ","
				+ "scsryEy1J3A-UcjkJmYkqffZ~1jHIltp2eQ1pp3mZNo,AQECAAE/WebOfTrust/0",
			"Introduction");
	}

	static FakeIdentity carol() {
		FakeIdentity carol = new FakeIdentity(CAROL_ID, "carol", requestURI(CAROL_ID, 5),
			null, "Freetalk", "Freechat");
		carol.properties.put("Freetalk.Version", "13");
		return carol;
	}

	static FakeIdentity dave() {
		return new FakeIdentity(DAVE_ID, "dave", requestURI(DAVE_ID, 16902), null, "Freechat");
	}

	static String requestURI(String id, int edition) {
		String cryptoKey = id.equals(CAROL_ID) || id.equals(BOB_ID)
			? "lH85ZwtgVD-VyorkXJ156NoWXA5qhYznaGtrwcHQ3Vs"
			: "OSOT4OEeg4xyYnwcGECZUX6~lnmYrZsz05Km7G7bvOQ";
		return "USK@" + id + "," + cryptoKey + ",AQACAAE/WebOfTrust/" + edition;
	}

	private static FCPPluginMessage request(String message) {
		SimpleFieldSet params = new SimpleFieldSet(true);
		params.putOverwrite("Message", message);
		return FCPPluginMessage.construct(params, null);
	}

	@Test
	public void testOwnIdentities() throws Exception {
		FakeIdentity alice = alice();
		FakeIdentity bob = bob();
		List<OwnIdentity> result = WoTReplyParser.parseOwnIdentities(
			WoTReplies.handleGetOwnIdentities(alice, bob));

		assertEquals(2, result.size());
		OwnIdentity a = result.get(0);
		assertEquals(ALICE_ID, a.getID());
		assertEquals("alice", a.getNickname());
		assertEquals(new FreenetURI(alice.requestURI), a.getRequestURI());
		assertEquals(new FreenetURI(alice.insertURI), a.getInsertURI());
		assertEquals(Arrays.asList("Introduction", "Freechat"), a.getContexts());
		assertTrue(a.hasFreechatContext());

		OwnIdentity b = result.get(1);
		assertEquals(BOB_ID, b.getID());
		assertEquals(Collections.singletonList("Introduction"), b.getContexts());
		assertFalse(b.hasFreechatContext());
		assertFalse(b.toString().contains("AQECAAE"));
	}

	@Test
	public void testNoOwnIdentity() throws Exception {
		assertTrue(WoTReplyParser.parseOwnIdentities(WoTReplies.handleGetOwnIdentities())
			.isEmpty());
	}

	@Test
	public void testOwnIdentityWithoutNicknameNorContext() throws Exception {
		FakeIdentity fresh = new FakeIdentity(ALICE_ID, null, alice().requestURI,
			alice().insertURI);
		OwnIdentity result = WoTReplyParser.parseOwnIdentities(
			WoTReplies.handleGetOwnIdentities(fresh)).get(0);
		assertNull(result.getNickname());
		assertTrue(result.getContexts().isEmpty());
	}

	@Test
	public void testIdentitiesByScore() throws Exception {
		FakeIdentity alice = alice();
		FakeIdentity carol = carol();
		FakeIdentity dave = dave();
		List<Identity> result = WoTReplyParser.parseIdentitiesByScore(
			WoTReplies.handleGetIdentitiesByScore(new FakeScore(alice, carol, 42, 1, 40),
				new FakeScore(alice, dave, 0, 2, 16)), ALICE_ID);

		assertEquals(2, result.size());
		Identity c = result.get(0);
		assertEquals(CAROL_ID, c.getID());
		assertEquals("carol", c.getNickname());
		assertEquals(new FreenetURI(carol.requestURI), c.getRequestURI());
		assertEquals(Arrays.asList("Freetalk", "Freechat"), c.getContexts());
		assertEquals(ALICE_ID, c.getTrusterID());
		assertTrue(c.hasScore());
		assertEquals(42, c.getScore());
		assertTrue(c.isAcceptedMember());

		Identity d = result.get(1);
		assertEquals(DAVE_ID, d.getID());
		assertEquals(0, d.getScore());
		assertTrue(d.isAcceptedMember());
	}

	@Test
	public void testNoIdentityByScore() throws Exception {
		assertTrue(WoTReplyParser.parseIdentitiesByScore(
			WoTReplies.handleGetIdentitiesByScore(), ALICE_ID).isEmpty());
	}

	@Test
	public void testNegativeScoreIsNoMember() throws Exception {
		Identity result = WoTReplyParser.parseIdentitiesByScore(
			WoTReplies.handleGetIdentitiesByScore(new FakeScore(alice(), dave(), -1, 1, 40)),
			ALICE_ID).get(0);
		assertEquals(-1, result.getScore());
		assertFalse(result.isAcceptedMember());
	}

	@Test
	public void testScoreOfAnotherTrusterIsRejected() {
		SimpleFieldSet reply = WoTReplies.handleGetIdentitiesByScore(
			new FakeScore(bob(), dave(), 10, 1, 40));
		try {
			WoTReplyParser.parseIdentitiesByScore(reply, ALICE_ID);
			fail();
		} catch(WoTException e) {
			assertSame(WoTException.Kind.BAD_REPLY, e.getKind());
		}
	}

	@Test
	public void testIdentityWithScore() throws Exception {
		FakeIdentity carol = carol();
		Identity result = WoTReplyParser.parseIdentity(
			WoTReplies.handleGetIdentity(carol, new FakeScore(alice(), carol, 7, 2, 16)),
			ALICE_ID);
		assertEquals(CAROL_ID, result.getID());
		assertEquals("carol", result.getNickname());
		assertEquals(new FreenetURI(carol.requestURI), result.getRequestURI());
		assertEquals(Arrays.asList("Freetalk", "Freechat"), result.getContexts());
		assertEquals(7, result.getScore());
		assertTrue(result.isAcceptedMember());
	}

	@Test
	public void testIdentityWithoutScore() throws Exception {
		Identity result = WoTReplyParser.parseIdentity(
			WoTReplies.handleGetIdentity(dave(), null), ALICE_ID);
		assertEquals(DAVE_ID, result.getID());
		assertFalse(result.hasScore());
		assertFalse(result.isAcceptedMember());
		try {
			result.getScore();
			fail();
		} catch(IllegalStateException e) {
			// Expected
		}
	}

	@Test
	public void testIdentityWithoutContext() throws Exception {
		FakeIdentity eve = new FakeIdentity(DAVE_ID, null, dave().requestURI, null);
		Identity result = WoTReplyParser.parseIdentity(
			WoTReplies.handleGetIdentity(eve, new FakeScore(alice(), eve, 0, 3, 2)), ALICE_ID);
		assertNull(result.getNickname());
		assertTrue(result.getContexts().isEmpty());
		assertFalse(result.isAcceptedMember());
	}

	/**
	 * GetIdentity may describe an own identity of the node, unlike GetIdentitiesByScore: it is
	 * never an accepted member, and its insert URI is ignored.
	 */
	@Test
	public void testOwnIdentityAsIdentity() throws Exception {
		FakeIdentity bob = bob();
		bob.contexts.add("Freechat");
		SimpleFieldSet reply =
			WoTReplies.handleGetIdentity(bob, new FakeScore(alice(), bob, 100, 0, 100));
		assertEquals("OwnIdentity", reply.get("Identities.0.Type"));
		assertEquals(bob.insertURI, reply.get("Identities.0.InsertURI"));
		Identity result = WoTReplyParser.parseIdentity(reply, ALICE_ID);
		assertEquals(BOB_ID, result.getID());
		assertTrue(result.isOwnIdentity());
		assertEquals(100, result.getScore());
		assertTrue(result.hasContext("Freechat"));
		assertFalse(result.isAcceptedMember());
		assertFalse(result.toString().contains("AQECAAE"));
	}

	/** The truster itself, as when another node lists the active identity in "Seen": WoT
	 *  gives it the highest Score. */
	@Test
	public void testTrusterAsIdentity() throws Exception {
		FakeIdentity alice = alice();
		Identity result = WoTReplyParser.parseIdentity(WoTReplies.handleGetIdentity(alice,
			new FakeScore(alice, alice, Integer.MAX_VALUE, 0, 100)), ALICE_ID);
		assertTrue(result.isOwnIdentity());
		assertEquals(Integer.MAX_VALUE, result.getScore());
		assertFalse(result.isAcceptedMember());
	}

	@Test
	public void testOtherIdentityIsNotOwn() throws Exception {
		FakeIdentity carol = carol();
		Identity result = WoTReplyParser.parseIdentity(
			WoTReplies.handleGetIdentity(carol, new FakeScore(alice(), carol, 1, 1, 40)),
			ALICE_ID);
		assertFalse(result.isOwnIdentity());
		assertTrue(result.isAcceptedMember());
	}

	@Test
	public void testUnknownTypeIsBadReply() {
		SimpleFieldSet reply = WoTReplies.handleGetIdentity(dave(), null);
		reply.putOverwrite("Identities.0.Type", "Nonexistent");
		assertBadReply(reply);
		reply.removeValue("Identities.0.Type");
		assertBadReply(reply);
	}

	@Test
	public void testMissingFieldIsBadReply() {
		SimpleFieldSet reply = WoTReplies.handleGetIdentity(dave(), null);
		reply.removeValue("Identities.0.ID");
		assertBadReply(reply);
	}

	@Test
	public void testInvalidURIIsBadReply() {
		SimpleFieldSet reply = WoTReplies.handleGetIdentity(dave(), null);
		reply.putOverwrite("Identities.0.RequestURI", "not a URI");
		assertBadReply(reply);
	}

	@Test
	public void testInvalidScoreIsBadReply() {
		SimpleFieldSet reply = WoTReplies.handleGetIdentity(dave(), null);
		reply.putOverwrite("Scores.0.Value", "high");
		assertBadReply(reply);
	}

	@Test
	public void testInvalidAmountIsBadReply() {
		SimpleFieldSet reply = WoTReplies.handleGetOwnIdentities(alice());
		reply.putOverwrite("Amount", "-1");
		try {
			WoTReplyParser.parseOwnIdentities(reply);
			fail();
		} catch(WoTException e) {
			assertSame(WoTException.Kind.BAD_REPLY, e.getKind());
		}
	}

	private static void assertBadReply(SimpleFieldSet reply) {
		try {
			WoTReplyParser.parseIdentity(reply, ALICE_ID);
			fail();
		} catch(WoTException e) {
			assertSame(WoTException.Kind.BAD_REPLY, e.getKind());
		}
	}

	@Test
	public void testCheckReplyReturnsTheParams() throws Exception {
		FCPPluginMessage request = request("AddContext");
		SimpleFieldSet params = WoTReplies.handleAddContext();
		assertSame(params, WoTReplyParser.checkReply("AddContext", "ContextAdded", null,
			ALICE_ID, WoTReplies.reply(request, params)));
	}

	@Test
	public void testUnknownIdentityError() {
		FCPPluginMessage request = request("GetIdentity");
		assertCheckFails(WoTException.Kind.UNKNOWN_IDENTITY, "GetIdentity", "Identity",
			DAVE_ID, ALICE_ID, WoTReplies.errorMessageFCP(request,
				"plugins.WebOfTrust.exceptions.UnknownIdentityException: " + DAVE_ID));
	}

	/** WoT throws the same exception when the truster is not an own identity: only the ID in
	 *  its message tells them apart. */
	@Test
	public void testUnknownTrusterError() {
		FCPPluginMessage request = request("GetIdentity");
		assertCheckFails(WoTException.Kind.UNKNOWN_OWN_IDENTITY, "GetIdentity", "Identity",
			DAVE_ID, CAROL_ID, WoTReplies.errorMessageFCP(request,
				"plugins.WebOfTrust.exceptions.UnknownIdentityException: " + CAROL_ID));
	}

	/** GetIdentity looks the identity up first. */
	@Test
	public void testUnknownIdentityWhichIsAlsoTheTruster() {
		FCPPluginMessage request = request("GetIdentity");
		assertCheckFails(WoTException.Kind.UNKNOWN_IDENTITY, "GetIdentity", "Identity",
			DAVE_ID, DAVE_ID, WoTReplies.errorMessageFCP(request,
				"plugins.WebOfTrust.exceptions.UnknownIdentityException: " + DAVE_ID));
	}

	/** In a request with only an own identity, the unknown one can only be the own one. */
	@Test
	public void testUnknownOwnIdentityError() {
		FCPPluginMessage request = request("GetIdentitiesByScore");
		assertCheckFails(WoTException.Kind.UNKNOWN_OWN_IDENTITY, "GetIdentitiesByScore",
			"Identities", null, BOB_ID, WoTReplies.errorMessageFCP(request,
				"plugins.WebOfTrust.exceptions.UnknownIdentityException: " + BOB_ID));
	}

	@Test
	public void testOtherError() {
		FCPPluginMessage request = request("AddContext");
		assertCheckFails(WoTException.Kind.ERROR, "AddContext", "ContextAdded", null, BOB_ID,
			WoTReplies.errorMessageFCP(request,
				"plugins.WebOfTrust.exceptions.InvalidParameterException: Invalid context"));
	}

	/** fred replies on its own, without params, when the handler of WoT throws. */
	@Test
	public void testErrorOfFred() {
		FCPPluginMessage request = request("GetOwnIdentities");
		assertCheckFails(WoTException.Kind.ERROR, "GetOwnIdentities", "OwnIdentities", null,
			null, FCPPluginMessage.constructReplyMessage(request, null, null, false,
				"InternalError", "FredPluginFCPMessageHandler threw."));
	}

	@Test
	public void testUnexpectedReply() {
		FCPPluginMessage request = request("GetOwnIdentities");
		assertCheckFails(WoTException.Kind.BAD_REPLY, "GetOwnIdentities", "OwnIdentities",
			null, null, WoTReplies.reply(request, WoTReplies.handleAddContext()));
	}

	private static void assertCheckFails(WoTException.Kind kind, String request,
			String expectedReply, String identityID, String ownIdentityID,
			FCPPluginMessage reply) {
		try {
			WoTReplyParser.checkReply(request, expectedReply, identityID, ownIdentityID, reply);
			fail();
		} catch(WoTException e) {
			assertSame(kind, e.getKind());
		}
	}
}
