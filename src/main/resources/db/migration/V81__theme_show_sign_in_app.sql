-- Naming the application on the hosted sign-in pages ("to continue to …") is opt-in per workspace.
ALTER TABLE workspace_theme
    ADD COLUMN show_sign_in_app BOOLEAN NOT NULL DEFAULT FALSE;
