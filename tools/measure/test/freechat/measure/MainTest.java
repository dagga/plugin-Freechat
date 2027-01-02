/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class MainTest {

	@Rule public final TemporaryFolder folder = new TemporaryFolder();

	private FakeFcpServer first;
	private FakeFcpServer second;
	private File out;
	private String output;

	@Before public void setUp() throws IOException {
		FakeFcpServer.Network network = new FakeFcpServer.Network();
		first = new FakeFcpServer(network, "a");
		second = new FakeFcpServer(network, "b");
		out = new File(folder.getRoot(), "results");
	}

	@After public void tearDown() throws IOException {
		first.close();
		second.close();
	}

	private static String hostAndPort(FakeFcpServer server) {
		return "127.0.0.1:" + server.getAddress().getPort();
	}

	private int run(String... args) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		int status = Main.run(args, new PrintStream(bytes, true, "UTF-8"),
			LiveRunTest.shortSettings());
		output = bytes.toString("UTF-8");
		return status;
	}

	private int runWithNodes(String command, String... more) throws IOException {
		List<String> args = new ArrayList<String>(Arrays.asList(command,
			"--author=" + hostAndPort(first), "--subscriber=" + hostAndPort(second),
			"--out=" + out));
		args.addAll(Arrays.asList(more));
		return run(args.toArray(new String[0]));
	}

	/** The hard rule of the tool: without the flag, only the plan. */
	@Test(timeout = 30000) public void withoutTheFlagNoConnection() throws IOException {
		assertEquals(0, runWithNodes("latency"));
		assertTrue(output, output.contains("PLAN"));
		assertTrue(output, output.contains("Nothing was sent"));
		assertEquals(0, runWithNodes("load", "--members=30"));
		assertTrue(output, output.contains("Members: 30"));
		assertEquals(0, run("flip-count", "--node=" + hostAndPort(first), "--out=" + out));
		assertTrue(output, output.contains("Nothing was sent"));
		assertEquals(0, first.getConnectionCount());
		assertEquals(0, second.getConnectionCount());
		assertFalse(out.exists());
	}

	/** The plugin by default; the options give back what was measured before. */
	@Test public void optionsGiveThePastVariants() throws IOException {
		assertEquals(0, run("latency", "--streams=1m:2"));
		assertTrue(output, output.contains("Author: as the plugin"));
		assertTrue(output, output.contains("Reader: as the plugin"));
		assertEquals(0, run("latency", "--streams=1m:2", "--no-fixes"));
		assertTrue(output, output.contains("as measured on 2027-01-02"));
		assertTrue(output, output.contains("both between two rounds, WITHOUT the fixes"));
		assertEquals(0, run("latency", "--streams=1m:2", "--no-overlap", "--no-look-ahead",
			"--no-local-checks", "--no-fixes"));
		assertTrue(output, output.contains("one insert at a time"));
		assertTrue(output, output.contains("awaited edition only, WITHOUT looks"));
		assertEquals(2, run("latency", "--overlap"));
	}

	@Test public void nodesHaveNoDefault() throws IOException {
		assertEquals(2, run("latency", "--" + Main.INSERT_FLAG));
		assertTrue(output, output.contains("--author, --subscriber and --out are needed"));
		assertEquals(2, run("flip-count", "--" + Main.FETCH_FLAG));
		assertTrue(output, output.contains("--node and --out are needed"));
		assertEquals(2, run("latency", "--author=127.0.0.1", "--" + Main.INSERT_FLAG));
		assertTrue(output, output.contains("is not HOST:PORT"));
		assertFalse(out.exists());
	}

	@Test public void refusesTheSameNode() throws IOException {
		assertEquals(2, run("latency", "--author=" + hostAndPort(first), "--subscriber="
			+ hostAndPort(first), "--out=" + out, "--" + Main.INSERT_FLAG));
		assertTrue(output, output.contains("the same node"));
		assertEquals(0, first.getConnectionCount());
	}

	/** The flag of the count, which only fetches, does not allow inserts. */
	@Test public void refusesWrongOptions() throws IOException {
		assertEquals(2, runWithNodes("latency", "--" + Main.FETCH_FLAG));
		assertEquals(2, runWithNodes("latency", "--" + Main.INSERT_FLAG + "=no"));
		assertEquals(2, runWithNodes("latency", "--members=5"));
		assertEquals(2, runWithNodes("latency", "--streams=20s"));
		assertEquals(2, runWithNodes("load", "--members=1000"));
		assertEquals(2, runWithNodes("load", "--duration=0h"));
		assertEquals(2, run("other"));
		assertEquals(2, run());
		assertEquals(0, first.getConnectionCount());
	}

	@Test public void neverOverwritesResults() throws IOException {
		assertTrue(out.mkdir());
		assertEquals(1, runWithNodes("latency", "--" + Main.INSERT_FLAG));
		assertTrue(output, output.contains("never overwritten"));
		assertEquals(0, first.getConnectionCount());
	}

	@Test(timeout = 30000) public void realRunWithTheFlag() throws IOException {
		assertEquals(output, 0, runWithNodes("latency", "--streams=1s:1",
			"--" + Main.INSERT_FLAG));
		assertTrue(output, output.contains("MEASUREMENT on two real nodes"));
		assertTrue(output, output.contains("End: complete"));
		assertEquals("[]", first.errors.toString());
		assertEquals("[]", second.errors.toString());
		assertEquals(0, first.runningAtDisconnect);
	}

	@Test public void durations() {
		assertEquals(20000, Main.parseDuration("20s"));
		assertEquals(900000, Main.parseDuration("15m"));
		assertEquals(3600000, Main.parseDuration("1h"));
	}
}
