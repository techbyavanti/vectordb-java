package dev.vectordb;

import java.util.List;

/** {@link FilterStrategy#EXACT}: never uses the graph; the caller scans the segment. */
final class ExactGraphFilter implements GraphFilter {

  @Override
  public boolean search(FilteredGraphQuery query, List<Candidate> out) {
    return false;
  }
}
