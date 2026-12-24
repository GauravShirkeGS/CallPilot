-- Option calls (buying CE or PE only). Existing rows are stocks with a lot size of 1.
ALTER TABLE trade_call ALTER COLUMN symbol TYPE varchar(40);
ALTER TABLE trade_call
    ADD COLUMN instrument  varchar(3)  NOT NULL DEFAULT 'EQ' CHECK (instrument IN ('EQ', 'OPT')),
    ADD COLUMN underlying  varchar(30),
    ADD COLUMN strike      numeric(12, 2) CHECK (strike > 0),
    ADD COLUMN option_type varchar(2)  CHECK (option_type IN ('CE', 'PE')),
    ADD COLUMN expiry      date,
    ADD COLUMN lot_size    integer     NOT NULL DEFAULT 1 CHECK (lot_size > 0),
    ADD COLUMN exchange    varchar(5),
    ADD COLUMN token       varchar(20);
ALTER TABLE trade_call ADD CONSTRAINT trade_call_option_complete CHECK (
    instrument = 'EQ'
    OR (underlying IS NOT NULL AND strike IS NOT NULL AND option_type IS NOT NULL AND expiry IS NOT NULL
        AND exchange IN ('NFO', 'BFO') AND token IS NOT NULL));

-- Quantities are always whole lots.
ALTER TABLE position ADD COLUMN lot_size integer NOT NULL DEFAULT 1 CHECK (lot_size > 0);
ALTER TABLE position ADD CONSTRAINT position_whole_lots CHECK (quantity % lot_size = 0 AND open_quantity % lot_size = 0);
