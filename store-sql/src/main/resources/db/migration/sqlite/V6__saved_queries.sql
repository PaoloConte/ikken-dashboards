-- Private to owner_id. connection_id is not a foreign key: deleting a connection leaves its saved queries in place
-- (contract 01). variables and view are JSON.
CREATE TABLE saved_queries (
    id            TEXT   NOT NULL PRIMARY KEY,
    owner_id      TEXT   NOT NULL,
    name          TEXT   NOT NULL,
    connection_id TEXT   NOT NULL,
    sql           TEXT   NOT NULL,
    variables     TEXT   NOT NULL,
    view          TEXT   NOT NULL,
    created_at    BIGINT NOT NULL,
    updated_at    BIGINT NOT NULL,
    CONSTRAINT fk_saved_queries_owner_id__id FOREIGN KEY (owner_id) REFERENCES users (id)
);
CREATE UNIQUE INDEX saved_queries_owner_id_name_unique ON saved_queries (owner_id, name);
