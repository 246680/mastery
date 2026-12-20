INSERT INTO item_version (id, concept, skill, prompt, options, answer, explanation, hints) VALUES
('q1-v1','affect','recognition','affect 作动词时常见的含义是什么？',
 '[{"id":"1","text":"影响"},{"id":"2","text":"抵达"},{"id":"3","text":"借用"},{"id":"4","text":"等待"}]',
 '1','这里考查 affect 作动词时的常见义。',
 ARRAY['它描述一件事对另一件事的作用。','想想天气会怎样改变出行计划。']),
('q2-v1','affect','context_choice','The delay may ___ attendance.',
 '[{"id":"1","text":"affect"},{"id":"2","text":"effect"},{"id":"3","text":"affected"},{"id":"4","text":"affecting"}]',
 '1','此处表示影响，may 后接动词原形 affect。',
 ARRAY['先看 may 后面需要哪类词。','此处需要表示“影响”的动词原形。']);
