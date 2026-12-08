import { useRef, useState } from "react";
import type { VectorRecord } from "../api/types";
import { ErrorBox, NeedCollection, Section, useAction } from "../components/common";
import { batches, parseJsonLines } from "../lib/jsonl";
import type { ParsedRecords } from "../lib/jsonl";
import type { PageProps } from "./PageProps";

/** Upload batches stay well below the request-size limit for 768-d vectors. */
const MAX_UI_BATCH = 500;
const SHOWN_ERRORS = 10;

export function LoadPage({ client, collection, info, refresh }: PageProps) {
  const [parsed, setParsed] = useState<ParsedRecords | null>(null);
  const [fileName, setFileName] = useState("");
  const [sent, setSent] = useState(0);
  const stop = useRef(false);
  const action = useAction();

  if (!collection) {
    return <NeedCollection />;
  }
  const name = collection.name;
  const dim = collection.dim;
  const batchSize = Math.min(MAX_UI_BATCH, info?.vectordb?.limits.maxBatch ?? MAX_UI_BATCH);

  async function read(file: File) {
    setSent(0);
    setFileName(file.name);
    setParsed(null);
    const result = await action.run(async () => parseJsonLines(await file.text(), dim));
    if (result) {
      setParsed(result);
    }
  }

  async function upload(records: VectorRecord[]) {
    stop.current = false;
    setSent(0);
    await action.run(async () => {
      let done = 0;
      for (const batch of batches(records, batchSize)) {
        if (stop.current) {
          throw new Error(`stopped after ${done.toLocaleString()} records`);
        }
        await client.upsert(name, batch);
        done += batch.length;
        setSent(done);
      }
    });
    await refresh();
  }

  const total = parsed?.records.length ?? 0;
  return (
    <Section title={`Load records into ${name}`}>
      <p className="muted">
        A JSON Lines file: one record per line, for example{" "}
        <code>{`{"id": "doc-1", "vector": [0.1, …], "metadata": {"year": 2024}, "text": "red apple"}`}</code>. Vectors
        must have {dim} numbers. A record with an existing ID replaces it. For a BEIR set with its embeddings, run{" "}
        <code>scripts/datasets/beir_to_jsonl.py scifact</code>.
      </p>
      <div className="row">
        <input
          type="file"
          accept=".jsonl,.ndjson,.json,application/json"
          onChange={(e) => {
            const file = e.target.files?.[0];
            if (file) {
              void read(file);
            }
          }}
        />
      </div>
      {parsed && (
        <>
          <p>
            {fileName}: {total.toLocaleString()} valid records
            {parsed.errors.length > 0 && <>, {parsed.errors.length.toLocaleString()} bad lines (not sent)</>}. Batches of{" "}
            {batchSize}.
          </p>
          {parsed.errors.length > 0 && (
            <ul className="errors">
              {parsed.errors.slice(0, SHOWN_ERRORS).map((e) => (
                <li key={e.line}>
                  line {e.line}: {e.message}
                </li>
              ))}
            </ul>
          )}
          <div className="row">
            <button
              type="button"
              className="primary"
              disabled={action.busy || total === 0}
              onClick={() => void upload(parsed.records)}
            >
              Upload {total.toLocaleString()} records
            </button>
            <button type="button" disabled={!action.busy} onClick={() => (stop.current = true)}>
              Stop
            </button>
            <progress max={Math.max(total, 1)} value={sent} />
            <span className="muted">
              {sent.toLocaleString()} / {total.toLocaleString()}
            </span>
          </div>
        </>
      )}
      <ErrorBox error={action.error} />
    </Section>
  );
}
