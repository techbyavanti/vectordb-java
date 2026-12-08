import { useCallback, useEffect, useMemo, useState } from "react";
import type { ComponentType } from "react";
import { readApiKey, writeApiKey } from "./api/apiKey";
import { ApiError, Client } from "./api/client";
import type { Collection, ServiceInfo } from "./api/types";
import { CollectionsPage } from "./pages/CollectionsPage";
import { ConsolePage } from "./pages/ConsolePage";
import { LoadPage } from "./pages/LoadPage";
import type { PageProps } from "./pages/PageProps";
import { RecordsPage } from "./pages/RecordsPage";
import { SearchPage } from "./pages/SearchPage";
import { ServicePage } from "./pages/ServicePage";

/** The pages, in menu order. A new page adds one entry (ADR-0011 decision 5). */
const PAGES: { id: string; title: string; component: ComponentType<PageProps> }[] = [
  { id: "collections", title: "Collections", component: CollectionsPage },
  { id: "load", title: "Load", component: LoadPage },
  { id: "search", title: "Search", component: SearchPage },
  { id: "records", title: "Records", component: RecordsPage },
  { id: "console", title: "Console", component: ConsolePage },
  { id: "service", title: "Service", component: ServicePage },
];

/** The URL hash holds the page and the collection: #/search?collection=docs */
function readHash(): { page: string; collection: string | undefined } {
  const [path = "", query = ""] = window.location.hash.replace(/^#\/?/, "").split("?");
  const page = PAGES.some((p) => p.id === path) ? path : "collections";
  return { page, collection: new URLSearchParams(query).get("collection") ?? undefined };
}

function writeHash(page: string, collection: string | undefined) {
  const query = collection ? `?collection=${encodeURIComponent(collection)}` : "";
  const next = `#/${page}${query}`;
  if (window.location.hash !== next) {
    window.location.hash = next;
  }
}

export function App() {
  const [apiKey, setApiKey] = useState(readApiKey);
  const [keyDraft, setKeyDraft] = useState(apiKey);
  const [route, setRoute] = useState(readHash);
  const [collections, setCollections] = useState<Collection[]>([]);
  const [info, setInfo] = useState<ServiceInfo | undefined>();
  const [error, setError] = useState<string | null>(null);
  const [recordId, setRecordId] = useState<string | undefined>();

  const client = useMemo(() => new Client(() => apiKey), [apiKey]);

  const refresh = useCallback(async () => {
    try {
      setCollections(await client.collections());
      setError(null);
    } catch (e) {
      const unauthorized = e instanceof ApiError && e.status === 401;
      setError(unauthorized ? "The service needs an API key: enter it at the top right." : String((e as Error).message));
      setCollections([]);
    }
  }, [client]);

  useEffect(() => {
    void refresh();
    client.info().then(setInfo, () => setInfo(undefined));
  }, [client, refresh]);

  useEffect(() => {
    const onHash = () => setRoute(readHash());
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);

  const go = (page: string, collection = route.collection) => {
    setRoute({ page, collection });
    writeHash(page, collection);
  };

  const collection = collections.find((c) => c.name === route.collection);
  const current = PAGES.find((p) => p.id === route.page) ?? PAGES[0]!;
  const Page = current.component;
  const props: PageProps = {
    client,
    collections,
    collection,
    info,
    recordId,
    refresh,
    select: (name) => go(route.page, name),
    openRecord: (id) => {
      setRecordId(id);
      go("records");
    },
  };

  return (
    <div className="app">
      <header className="top">
        <h1>vectordb</h1>
        <nav aria-label="Pages">
          {PAGES.map((p) => (
            <a
              key={p.id}
              href={`#/${p.id}${route.collection ? `?collection=${encodeURIComponent(route.collection)}` : ""}`}
              aria-current={p.id === current.id ? "page" : undefined}
            >
              {p.title}
            </a>
          ))}
        </nav>
        <label className="picker">
          Collection
          <select value={collection?.name ?? ""} onChange={(e) => go(route.page, e.target.value || undefined)}>
            <option value="">(none)</option>
            {collections.map((c) => (
              <option key={c.name} value={c.name}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        <form
          className="key"
          onSubmit={(e) => {
            e.preventDefault();
            writeApiKey(keyDraft);
            setApiKey(keyDraft);
          }}
        >
          <input
            type="password"
            value={keyDraft}
            onChange={(e) => setKeyDraft(e.target.value)}
            placeholder="API key"
            aria-label="API key"
            autoComplete="off"
          />
          <button type="submit">Use key</button>
        </form>
      </header>
      <main>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <Page {...props} />
      </main>
    </div>
  );
}
