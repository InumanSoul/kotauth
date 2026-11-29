-- V76: An invite can name the application the user returns to after accepting it.
--
-- Null for password-reset tokens and for invites sent without an application. Deleting the
-- application keeps the invite valid; the user is then sent to the account portal instead.

ALTER TABLE password_reset_tokens
    ADD COLUMN application_id INTEGER NULL REFERENCES clients(id) ON DELETE SET NULL;
