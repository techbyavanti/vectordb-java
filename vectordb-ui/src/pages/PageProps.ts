import type { Client } from "../api/client";
import type { Collection, ServiceInfo } from "../api/types";

/** What every page gets from the app shell. */
export interface PageProps {
  client: Client;
  collections: Collection[];
  /** The selected collection, or undefined. */
  collection: Collection | undefined;
  info: ServiceInfo | undefined;
  select(name: string | undefined): void;
  /** Reloads the collection list (record counts change after writes). */
  refresh(): Promise<void>;
  /** Opens the Records page with this record ID. */
  openRecord(id: string): void;
  /** The record ID that another page asked the Records page to open. */
  recordId: string | undefined;
}
