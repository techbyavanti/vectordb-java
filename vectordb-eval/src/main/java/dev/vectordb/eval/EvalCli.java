package dev.vectordb.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Evaluates a TREC run file against judgments and prints JSON: {@code {"mean": {...}, "per_query":
 * {...}, "queries": n}}.
 *
 * <p>Usage: {@code EvalCli <qrels> <run>}. Used by {@code scripts/eval/crosscheck_metrics.py} to
 * compare these metrics with {@code pytrec_eval}.
 *
 * <p>A command-line program; it runs on one thread.
 */
public final class EvalCli {

  private EvalCli() {}

  public static void main(String[] args) throws Exception {
    if (args.length != 2) {
      System.err.println("usage: EvalCli <qrels> <run>");
      System.exit(2);
    }
    Metrics.Evaluation ev =
        Metrics.evaluate(Run.read(Path.of(args[1])), Qrels.read(Path.of(args[0])));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("queries", ev.queries());
    out.put("mean", ev.mean());
    out.put("per_query", ev.perQuery());
    new ObjectMapper().writeValue(System.out, out);
    System.out.println();
  }
}
