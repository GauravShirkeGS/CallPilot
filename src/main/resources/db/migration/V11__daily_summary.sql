-- The day whose 15:35 summary was last sent, so it goes out once per trading day, late after a restart if missed.
ALTER TABLE app_state ADD COLUMN summary_day date;
