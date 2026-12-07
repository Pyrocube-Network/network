package net.pyrocube.core.internal.pump.region;

import java.io.PrintStream;
import java.nio.file.Path;

/**
 * Command line front end of {@link PumpVerifier}.
 *
 * <pre>
 * verify  &lt;directory&gt; [--threads=N]
 * compact &lt;directory&gt; [--drop-damaged] [--threads=N]
 * </pre>
 *
 * <p>{@code directory} is a region directory or a dimension directory containing {@code region/}.
 * Stop the server before {@code compact}. Exit code 0: nothing wrong; 1: problems were found or a
 * region could not be compacted; 2: usage error. From Gradle: {@code ./gradlew
 * :core:internal:verifyWorld -Pmode=verify -Pdir=world/dimensions/minecraft/overworld}.
 */
public final class PumpVerifyTool {
    private PumpVerifyTool() {}

    public static void main(String[] args) throws Exception {
        final int code = run(args, System.out);
        if (code != 0) System.exit(code);
    }

    public static int run(String[] args, PrintStream out) throws Exception {
        if (args.length < 2) return usage(out);
        final String mode = args[0];
        final Path directory = Path.of(args[1]);
        boolean dropDamaged = false;
        int threads = PumpOptions.defaults().parallelism();
        for (int i = 2; i < args.length; i++) {
            final String arg = args[i];
            try {
                if (arg.equals("--drop-damaged") && mode.equals("compact")) {
                    dropDamaged = true;
                } else if (arg.startsWith("--threads=")) {
                    threads = Integer.parseInt(arg.substring(arg.indexOf('=') + 1));
                    if (threads < 1) throw new IllegalArgumentException();
                } else {
                    out.println("Unknown option " + arg);
                    return usage(out);
                }
            } catch (IllegalArgumentException e) {
                out.println("Invalid option " + arg);
                return usage(out);
            }
        }
        switch (mode) {
            case "verify" -> {
                final PumpVerifier.Report report = PumpVerifier.verify(directory, threads);
                out.println(report);
                for (PumpVerifier.Problem p : report.problems()) out.println("  problem: " + p);
                return report.clean() ? 0 : 1;
            }
            case "compact" -> {
                final PumpVerifier.CompactReport report =
                        PumpVerifier.compact(directory, dropDamaged, threads);
                out.println(report);
                for (PumpVerifier.Problem p : report.dropped()) out.println("  dropped: " + p);
                for (PumpVerifier.Problem p : report.problems()) out.println("  problem: " + p);
                return report.clean() ? 0 : 1;
            }
            default -> {
                out.println("Unknown mode " + mode);
                return usage(out);
            }
        }
    }

    private static int usage(PrintStream out) {
        out.println("usage: verify <directory> [--threads=N]");
        out.println(
                "       compact <directory> [--drop-damaged] [--threads=N]   (stop the server first)");
        return 2;
    }
}
