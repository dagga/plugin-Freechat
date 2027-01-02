/* This code is part of Freenet. It is distributed under the GNU General
 * Public License, version 2 (or at your option any later version). See
 * http://www.gnu.org/ for further details of the GPL. */
package freechat.measure;

import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import plugins.Freechat.engine.EngineExecutor;
import plugins.Freechat.engine.SingleThreadExecutor;

/** The command line of the measurement tool: doc/measurements.md. */
public final class Main {

	/** Without this flag, nothing but the plan is printed, and no connection is opened. */
	static final String INSERT_FLAG = "yes-insert-on-the-real-network";

	/** The same for the count of the announcements of FLIP, which only fetches. */
	static final String FETCH_FLAG = "yes-fetch-from-the-real-network";

	private static final String USAGE = "Usage: latency | load | flip-count, then options:\n"
		+ "latency (issue #5) and load (issue #6):\n"
		+ "  --author=HOST:PORT --subscriber=HOST:PORT  the FCP ports of two nodes, no default\n"
		+ "  --out=DIRECTORY     a new directory for the results\n"
		+ "  --seed=NUMBER       of the schedule, never of the keys (1)\n"
		+ "  Without the next four options, the tool does as the plugin.\n"
		+ "  --no-overlap        wait for the end of an insert before the next one\n"
		+ "  --no-look-ahead     do not request the edition after the awaited one in each round\n"
		+ "  --no-local-checks   do not look in the datastore\n"
		+ "  --no-fixes          without what the plugin added after the run of 2027-01-02\n"
		+ "  --text-bytes=N      size of the messages (100)\n"
		+ "  --max-inserts=N --max-requests=N --max-duration=1h  hard limits of this run\n"
		+ "  --peers-checked-by-hand  if the nodes refuse to tell their peers\n"
		+ "  --" + INSERT_FLAG + "  without it, only the plan is printed\n"
		+ "latency only:\n"
		+ "  --streams=GAP:MESSAGES[xAUTHORS],...  (20s:90,2m:60,15m:25x4,90m:4x2)\n"
		+ "load only:\n"
		+ "  --members=N (10) --message-every=5m  per member, on average --duration=1h\n"
		+ "flip-count (issue #43):\n"
		+ "  --node=HOST:PORT --out=DIRECTORY\n"
		+ "  --past-days=14 --days=0  how many days, before today and from today on\n"
		+ "  --interval=1h       between two rounds of the days from today on\n"
		+ "  --" + FETCH_FLAG + "  without it, only the plan is printed\n";

	private final Map<String, String> options = new HashMap<String, String>();
	private final PrintStream out;

	/** The delays of the plugin; the tests give shorter ones. */
	private final Settings settings;

	private Main(PrintStream out, Settings settings) {
		this.out = out;
		this.settings = settings;
	}

	public static void main(String[] args) throws IOException {
		int status = run(args, System.out, new Settings());
		if(status != 0)
			System.exit(status);
	}

	/** @return The exit status: 0, 1 if the run failed, 2 for a wrong command line. */
	static int run(String[] args, PrintStream out, Settings settings) {
		try {
			return new Main(out, settings).execute(args);
		} catch(IllegalArgumentException e) {
			out.println(e.getMessage());
			out.println();
			out.print(USAGE);
			return 2;
		} catch(IOException e) {
			out.println("Failed: " + e.getMessage());
			return 1;
		}
	}

	private int execute(String[] args) throws IOException {
		if(args.length == 0)
			throw new IllegalArgumentException("No command");
		for(int i = 1; i < args.length; i++) {
			if(!args[i].startsWith("--"))
				throw new IllegalArgumentException("Not an option: " + args[i]);
			String[] parts = args[i].substring(2).split("=", 2);
			options.put(parts[0], parts.length == 2 ? parts[1] : "");
		}
		switch(args[0]) {
		case "latency":
		case "load":
			return measure(args[0].equals("load"));
		case "flip-count":
			return countFlip();
		default:
			throw new IllegalArgumentException("Unknown command: " + args[0]);
		}
	}

	// The measurements -----------------------------------------------------------------------

	private int measure(boolean load) throws IOException {
		settings.seed = number("seed", "1", Long.MIN_VALUE, Long.MAX_VALUE);
		settings.overlap = !flag("no-overlap");
		settings.lookAhead = !flag("no-look-ahead");
		settings.fixes = !flag("no-fixes");
		settings.localChecks = !flag("no-local-checks");
		settings.textBytes = (int)number("text-bytes", "100", 30, 400);
		if(load) {
			int members = (int)number("members", "10", 1, 100);
			settings.addRoom(members, duration("message-every", "5m"), duration("duration", "1h"));
		} else
			addStreams(option("streams", "20s:90,2m:60,15m:25x4,90m:4x2"));
		long maxInserts = number("max-inserts", "1000000", 1, 1000000);
		long maxRequests = number("max-requests", "1000000", 1, 1000000);
		long maxDuration = duration("max-duration", "100h");
		InetSocketAddress author = address("author");
		InetSocketAddress subscriber = address("subscriber");
		boolean approved = flag(INSERT_FLAG);
		boolean checkedByHand = flag("peers-checked-by-hand");
		String directory = options.remove("out");
		checkNoOptionLeft();

		Plan plan = new Plan(settings);
		plan.setCeilings(maxInserts, maxRequests, maxDuration);
		out.println(plan.format());
		if(!approved) {
			out.println("Nothing was sent. Add --" + INSERT_FLAG + " to run it for real.");
			return 0;
		}
		if(author == null || subscriber == null || directory == null)
			throw new IllegalArgumentException(
				"--author, --subscriber and --out are needed for a real run");
		if(author.equals(subscriber))
			throw new IllegalArgumentException("The author and the subscriber are the same node");
		Path path = newDirectory(directory);
		final LiveRun run = new LiveRun(settings, author, subscriber, path, checkedByHand);
		StopHook hook = new StopHook(new Runnable() {
			@Override public void run() {
				run.stop("interrupted by the user");
			}
		});
		String reason;
		try {
			reason = run.execute();
		} finally {
			hook.done();
		}
		out.println(new String(Files.readAllBytes(path.resolve("summary.txt")),
			StandardCharsets.UTF_8));
		return reason.startsWith("complete") ? 0 : 1;
	}

	private void addStreams(String streams) {
		for(String stream : streams.split(",")) {
			Matcher matcher = Pattern
				.compile("(\\w+):(\\d{1,4})(?:x(\\d{1,2}))?").matcher(stream);
			if(!matcher.matches())
				throw new IllegalArgumentException("Not GAP:MESSAGES[xAUTHORS]: " + stream);
			int authors = matcher.group(3) == null ? 1 : Integer.parseInt(matcher.group(3));
			for(int i = 0; i < authors; i++)
				settings.addIsolatedStream(matcher.group(1), i, parseDuration(matcher.group(1)),
					Integer.parseInt(matcher.group(2)));
		}
	}

	// FLIP -----------------------------------------------------------------------------------

	private int countFlip() throws IOException {
		final int pastDays = (int)number("past-days", "14", 0, 60);
		final int nextDays = (int)number("days", "0", 0, 60);
		final long interval = duration("interval", "1h");
		InetSocketAddress node = address("node");
		boolean approved = flag(FETCH_FLAG);
		String directory = options.remove("out");
		checkNoOptionLeft();
		if(pastDays + nextDays == 0 || interval < TimeUnit.MINUTES.toMillis(10)
				|| interval > TimeUnit.HOURS.toMillis(12))
			throw new IllegalArgumentException("Nothing to count, or --interval not 10m to 12h");

		out.println("PLAN: " + pastDays + " past days, once, then " + nextDays + " days from today"
			+ " on, every " + interval / 60000 + " min.");
		out.println("No insert. About " + FlipCount.plannedRequests(pastDays, nextDays, interval)
			+ " bulk requests of a KSK of at most 512 bytes if nothing is found, and up to "
			+ FlipCount.WINDOW + " more per announcement found, for at most "
			+ FlipCount.MAX_INDEX + " indices per day.");
		if(!approved) {
			out.println("Nothing was sent. Add --" + FETCH_FLAG + " to run it for real.");
			return 0;
		}
		if(node == null || directory == null)
			throw new IllegalArgumentException("--node and --out are needed for a real run");
		Path path = newDirectory(directory);
		final EngineExecutor executor = new SingleThreadExecutor();
		final CountDownLatch ended = new CountDownLatch(1);
		StopHook hook = new StopHook(new Runnable() {
			@Override public void run() {
				ended.countDown();
			}
		});
		final String[] lost = new String[1];
		try(FcpTransport transport = new FcpTransport(node, executor,
				new FcpTransport.LossListener() {
					@Override public void onLost(String reason) {
						lost[0] = reason;
						ended.countDown();
					}
				});
				PrintWriter csv = new PrintWriter(Files.newBufferedWriter(
					path.resolve("announcements.csv"), StandardCharsets.UTF_8))) {
			final FlipCount count = new FlipCount(executor, transport, pastDays, nextDays,
				interval, csv, new Runnable() {
					@Override public void run() {
						ended.countDown();
					}
				});
			executor.execute(new Runnable() {
				@Override public void run() {
					count.start();
				}
			});
			try {
				ended.await();
			} catch(InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			transport.close();
			executor.shutdown();
			String summary = (lost[0] == null ? "" : "Connection lost: " + lost[0] + "\n")
				+ count.summary();
			Files.write(path.resolve("summary.txt"), summary.getBytes(StandardCharsets.UTF_8));
			out.println(summary);
		} finally {
			executor.shutdown();
			hook.done();
		}
		return lost[0] == null ? 0 : 1;
	}

	/** On Ctrl-C or SIGTERM, stops the run and keeps the program alive until its requests are
	 *  cancelled and its results written. */
	private static final class StopHook extends Thread {
		private static final long MAX_WAIT = 90;

		private final Runnable stop;
		private final CountDownLatch done = new CountDownLatch(1);

		StopHook(Runnable stop) {
			this.stop = stop;
			Runtime.getRuntime().addShutdownHook(this);
		}

		@Override public void run() {
			stop.run();
			try {
				done.await(MAX_WAIT, TimeUnit.SECONDS);
			} catch(InterruptedException e) {
				// The program ends.
			}
		}

		void done() {
			done.countDown();
			try {
				Runtime.getRuntime().removeShutdownHook(this);
			} catch(IllegalStateException e) {
				// The program is ending.
			}
		}
	}

	// Options --------------------------------------------------------------------------------

	private String option(String name, String defaultValue) {
		String value = options.remove(name);
		return value == null ? defaultValue : value;
	}

	private boolean flag(String name) {
		String value = options.remove(name);
		if(value != null && !value.isEmpty())
			throw new IllegalArgumentException("--" + name + " has no value");
		return value != null;
	}

	private void checkNoOptionLeft() {
		if(!options.isEmpty())
			throw new IllegalArgumentException("Unknown option: --"
				+ options.keySet().iterator().next());
	}

	private long number(String name, String defaultValue, long min, long max) {
		String value = option(name, defaultValue);
		try {
			long number = Long.parseLong(value);
			if(number >= min && number <= max)
				return number;
		} catch(NumberFormatException e) {
			// Below.
		}
		throw new IllegalArgumentException("--" + name + "=" + value + " is not a number"
			+ (min == Long.MIN_VALUE ? "" : " from " + min + " to " + max));
	}

	private long duration(String name, String defaultValue) {
		return parseDuration(option(name, defaultValue));
	}

	static long parseDuration(String text) {
		Matcher matcher =
			Pattern.compile("(\\d{1,6})([smh])").matcher(text);
		if(!matcher.matches() || Integer.parseInt(matcher.group(1)) == 0)
			throw new IllegalArgumentException("Not a duration such as 20s, 5m or 1h: " + text);
		int number = Integer.parseInt(matcher.group(1));
		char unit = matcher.group(2).charAt(0);
		return (unit == 's' ? TimeUnit.SECONDS : unit == 'm' ? TimeUnit.MINUTES : TimeUnit.HOURS)
			.toMillis(number);
	}

	/** @return The address given for a node, or null: there is no default on purpose. */
	private InetSocketAddress address(String name) {
		String value = options.remove(name);
		if(value == null)
			return null;
		int colon = value.lastIndexOf(':');
		int port = -1;
		try {
			port = Integer.parseInt(value.substring(colon + 1));
		} catch(NumberFormatException e) {
			// Below.
		}
		if(colon <= 0 || port < 1 || port > 65535)
			throw new IllegalArgumentException("--" + name + "=" + value + " is not HOST:PORT");
		InetSocketAddress address = new InetSocketAddress(value.substring(0, colon), port);
		if(address.isUnresolved())
			throw new IllegalArgumentException("Unknown host in --" + name + "=" + value);
		return address;
	}

	private static Path newDirectory(String name) throws IOException {
		Path path = Paths.get(name);
		if(Files.exists(path))
			throw new IOException(path + " exists already: results are never overwritten");
		return Files.createDirectories(path);
	}
}
