import { useEffect, useState } from "react";
import type { FormEvent } from "react";
import type { Client } from "../api/client";
import type { ScrollPage, ScrollRequest } from "../api/types";
import { ErrorBox, JsonView, Section, useAction } from "../components/common";
import { back, currentAfter, FIRST_PAGE, forward, pageNumber } from "../lib/pager";
import type { Cursors } from "../lib/pager";
import { parseJsonObject } from "../lib/vector";

const DEFAULT_PAGE_SIZE = 20;
const SHOWN_TEXT = 120;

interface Props {
  client: Client;
  collection: string;
  /** The largest page the service accepts (its batch limit). */
  maxPageSize: number;
  /** Changes when records change, so the current page loads again. */
  version: number;
  open(id: string): void;
}

/** Lists the records of a collection page by page, in ID order, with an optional filter. */
export function RecordBrowser({ client, collection, maxPageSize, version, open }: Props) {
  const [filterText, setFilterText] = useState("");
  const [size, setSize] = useState(String(Math.min(DEFAULT_PAGE_SIZE, maxPageSize)));
  const [cursors, setCursors] = useState<Cursors>(FIRST_PAGE);
  const [page, setPage] = useState<ScrollPage | null>(null);
  const action = useAction();

  async function show(target: Cursors) {
    const result = await action.run(() => {
      const request: ScrollRequest = { limit: Number(size) };
      const after = currentAfter(target);
      if (after !== undefined) {
        request.after = after;
      }
      const filter = parseJsonObject(filterText, "the filter");
      if (filter) {
        request.filter = filter;
      }
      return client.scroll(collection, request);
    });
    if (result) {
      setCursors(target);
      setPage(result);
    }
  }

  useEffect(() => {
    setPage(null);
    void show(FIRST_PAGE);
    // Load again when the collection or its records change; `show` changes on every render.
  }, [collection, version]);

  function submit(e: FormEvent) {
    e.preventDefault();
    void show(FIRST_PAGE);
  }

  const next = page?.next;
  return (
    <Section title={`Browse ${collection}`}>
      <form onSubmit={submit} className="stack">
        <label>
          Filter (JSON, optional)
          <textarea
            rows={2}
            value={filterText}
            onChange={(e) => setFilterText(e.target.value)}
            placeholder='{"year": {"$gte": 2020}}'
          />
        </label>
        <div className="row">
          <label>
            Records per page
            <input type="number" min={1} max={maxPageSize} value={size} onChange={(e) => setSize(e.target.value)} />
          </label>
          <button type="submit" className="primary" disabled={action.busy}>
            List
          </button>
        </div>
      </form>
      <ErrorBox error={action.error} />
      {page && (
        <>
          {page.records.length === 0 ? (
            <p className="muted">No records.</p>
          ) : (
            <table>
              <thead>
                <tr>
                  <th>ID</th>
                  <th>Metadata</th>
                  <th>Text</th>
                </tr>
              </thead>
              <tbody>
                {page.records.map((r) => (
                  <tr key={r.id}>
                    <td>
                      <button type="button" className="link" onClick={() => open(r.id)}>
                        {r.id}
                      </button>
                    </td>
                    <td>
                      <JsonView value={r.metadata} />
                    </td>
                    <td className="muted">{shorten(r.text ?? "")}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <div className="row">
            <button type="button" onClick={() => void show(back(cursors))} disabled={action.busy || pageNumber(cursors) === 1}>
              Previous
            </button>
            <span className="muted">Page {pageNumber(cursors)}</span>
            <button type="button" onClick={() => next && void show(forward(cursors, next))} disabled={action.busy || !next}>
              Next
            </button>
          </div>
        </>
      )}
    </Section>
  );
}

function shorten(text: string): string {
  return text.length > SHOWN_TEXT ? `${text.slice(0, SHOWN_TEXT)}…` : text;
}
