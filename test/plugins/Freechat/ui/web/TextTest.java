/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package plugins.Freechat.ui.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import plugins.Freechat.chat.ChatException;
import plugins.Freechat.chat.ChatListener;
import plugins.Freechat.chat.ChatMessage;
import plugins.Freechat.chat.ChatStatus;
import plugins.Freechat.chat.RoomView;

public final class TextTest {

	@Test
	public void testParametersAreReplacedOnce() {
		assertEquals("Invalid: a ${reason} b",
			Text.get("Error.Invalid", "reason", "a ${reason} b"));
		assertEquals("Invalid: ${other}", Text.get("Error.Invalid", "reason", "${other}"));
		assertEquals("No.Such.Key", Text.get("No.Such.Key"));
	}

	/** The keys made of an enum value have a text for every value. */
	@Test
	public void testEveryEnumValueHasAText() {
		List<String> keys = new ArrayList<String>();
		for(ChatMessage.Failure failure : ChatMessage.Failure.values())
			keys.add("Failure." + failure.name());
		for(ChatListener.Departure departure : ChatListener.Departure.values())
			keys.add("Notice.Left." + departure.name());
		for(RoomView.OwnPresence presence : RoomView.OwnPresence.values())
			keys.add("Notice.Presence." + presence.name());
		for(ChatStatus.Problem problem : ChatStatus.Problem.values())
			keys.add("Problem." + problem.name());
		for(ChatException.Kind kind : ChatException.Kind.values())
			keys.add("Error." + kind.name());
		for(String key : Actions.HELP)
			keys.add(key);
		for(String key : keys)
			assertTrue(key, Text.has(key));
	}

	/** Every key which the sources ask for has a text. */
	@Test
	public void testEveryKeyUsedHasAText() throws IOException {
		Pattern call = Pattern.compile("Text\\.get\\(\\s*\"([^\"]+)\"");
		File directory = new File("src/plugins/Freechat/ui/web");
		File[] sources = directory.listFiles();
		assertTrue(directory.getAbsolutePath(), sources != null && sources.length > 0);
		List<String> missing = new ArrayList<String>();
		for(File source : sources) {
			if(!source.getName().endsWith(".java"))
				continue;
			String code = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
			Matcher matcher = call.matcher(code);
			while(matcher.find()) {
				// A key ending with a dot is completed with an enum value: see below.
				if(!matcher.group(1).endsWith(".") && !Text.has(matcher.group(1)))
					missing.add(source.getName() + ": " + matcher.group(1));
			}
		}
		assertTrue(missing.toString(), missing.isEmpty());
	}

	@Test
	public void testPartsAlternateTextAndParameters() {
		assertEquals(Arrays.asList("", "member", " joined ", "room", ""),
			Text.parts("Notice.Joined"));
		assertEquals(Arrays.asList("No.Such.Key"), Text.parts("No.Such.Key"));
	}
}
