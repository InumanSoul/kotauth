-- V80: Optional error and success colors for the hosted pages' alerts. NULL keeps the default,
-- picked from the surface's brightness so the text reads on it.

ALTER TABLE workspace_theme
    ADD COLUMN error_color   VARCHAR(30),
    ADD COLUMN success_color VARCHAR(30);
