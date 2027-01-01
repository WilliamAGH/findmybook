const UPSERT_BOOK_AUTHORS_SQL = "CALL public.upsert_book_authors($1::uuid, $2::text[])";

/** @typedef {(statement: string, parameters: [bookId: string | undefined, rawAuthorNames: unknown]) => Promise<unknown>} UpsertBookAuthorsQuery */

/**
 * Delegates all author normalization, ordering, and persistence policy to PostgreSQL.
 * @param {{query: UpsertBookAuthorsQuery}} client
 * @param {Parameters<UpsertBookAuthorsQuery>[1][0]} bookId
 * @param {unknown} rawAuthorNames
 */
export async function upsertBookAuthors(client, bookId, rawAuthorNames) {
  await client.query(UPSERT_BOOK_AUTHORS_SQL, [bookId, rawAuthorNames]);
}
