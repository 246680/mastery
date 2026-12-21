CREATE TABLE course (
 goal_id text PRIMARY KEY REFERENCES goal ON DELETE CASCADE,
 state jsonb NOT NULL,
 changed timestamptz NOT NULL
);
CREATE TABLE course_turn (
 goal_id text REFERENCES course ON DELETE CASCADE,
 version integer NOT NULL, action text NOT NULL, input text NOT NULL,
 reply text NOT NULL, stage text NOT NULL, at timestamptz NOT NULL,
 PRIMARY KEY(goal_id,version)
);
CREATE TABLE course_card (
 card text PRIMARY KEY REFERENCES memory,
 goal_id text REFERENCES course, module int NOT NULL
);
CREATE INDEX course_card_goal ON course_card(goal_id);
