/*
 * YourHRM Formula Language (YFL) 1.0, ADR-0008. Excel-like expressions:
 * literals, + - * / &, comparisons, function calls and bare identifiers (host-defined references).
 * No loops, assignments, user functions or recursion. Precedence as in Excel, highest first:
 * unary minus, * /, + -, &, comparisons. Number format is fixed (decision P9-02): '.' decimal point,
 * ',' argument separator, whatever the user's locale.
 */
grammar Yfl;

options { caseInsensitive = true; }

formula : expr EOF ;

expr
    : MINUS expr                                    # Negate
    | expr op=(STAR | SLASH) expr                   # Multiplicative
    | expr op=(PLUS | MINUS) expr                   # Additive
    | expr AMP expr                                 # Concat
    | expr op=(EQ | NE | LT | LE | GT | GE) expr     # Comparison
    | primary                                       # Atom
    ;

primary
    : NUMBER                                        # NumberLiteral
    | STRING                                        # StringLiteral
    | (TRUE | FALSE)                                # BooleanLiteral
    | IDENT LPAREN (expr (COMMA expr)*)? RPAREN     # Call
    | IDENT                                         # Reference
    | LPAREN expr RPAREN                            # Parens
    ;

TRUE   : 'TRUE' ;
FALSE  : 'FALSE' ;
NUMBER : [0-9]+ ('.' [0-9]+)? ;
STRING : '"' (~["\r\n] | '""')* '"' ;
IDENT  : [A-Z_] [A-Z0-9_]* ;
PLUS   : '+' ;
MINUS  : '-' ;
STAR   : '*' ;
SLASH  : '/' ;
AMP    : '&' ;
LE     : '<=' ;
GE     : '>=' ;
NE     : '<>' ;
EQ     : '=' ;
LT     : '<' ;
GT     : '>' ;
LPAREN : '(' ;
RPAREN : ')' ;
COMMA  : ',' ;
SEMI   : ';' ;
WS     : [ \t\r\n]+ -> skip ;
UNKNOWN : . ;
