"""The operators' list of SMS headers, read anew every night (server-interfaces.md 4.4, headers).

lists    reading the list and deriving the two pack parts; shared with
         tools/sender-headers/gen.py, so this file imports nothing
parts    which two sender parts are in force: tonight's, or the committed ones
stage    the nightly stage
"""
