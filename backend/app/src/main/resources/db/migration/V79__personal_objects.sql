CREATE TABLE user_object_rel (
    user_id BIGINT NOT NULL,
    space_id BIGINT NOT NULL,
    object_type VARCHAR(32) NOT NULL,
    object_id BIGINT NOT NULL,
    last_visited_at DATETIME(6) NULL,
    favorited_at DATETIME(6) NULL,
    PRIMARY KEY (user_id, space_id, object_type, object_id),
    KEY idx_user_object_recent (user_id, last_visited_at),
    KEY idx_user_object_favorite (user_id, favorited_at)
);
