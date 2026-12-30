-- The points a submission earned and the points its problem had when it was judged; both null when the problem has none.
ALTER TABLE t_submissions ADD COLUMN score integer;
ALTER TABLE t_submissions ADD COLUMN max_score integer;
