-- NULL uses the login name without copying it into the editable nickname.
ALTER TABLE learner_profile ALTER COLUMN nickname DROP NOT NULL;
