'use strict';

const vscode = require('vscode');

// Official Minecraft §0..§f formatting color palette
const MC_PALETTE = {
    '0': [0x00, 0x00, 0x00], '1': [0x00, 0x00, 0xAA], '2': [0x00, 0xAA, 0x00], '3': [0x00, 0xAA, 0xAA],
    '4': [0xAA, 0x00, 0x00], '5': [0xAA, 0x00, 0xAA], '6': [0xFF, 0xAA, 0x00], '7': [0xAA, 0xAA, 0xAA],
    '8': [0x55, 0x55, 0x55], '9': [0x55, 0x55, 0xFF], 'a': [0x55, 0xFF, 0x55], 'b': [0x55, 0xFF, 0xFF],
    'c': [0xFF, 0x55, 0x55], 'd': [0xFF, 0x55, 0xFF], 'e': [0xFF, 0xFF, 0x55], 'f': [0xFF, 0xFF, 0xFF]
};

function toHex2(v) {
    return Math.max(0, Math.min(255, Math.round(v * 255))).toString(16).toUpperCase().padStart(2, '0');
}

function activate(context) {
    const colorProvider = {
        provideDocumentColors(document) {
            const colors = [];
            const text = document.getText();
            const regex = /#([0-9a-fA-F]{8}|[0-9a-fA-F]{6})(?![0-9a-zA-Z_])|\u00A7([0-9a-fA-F])(?![0-9a-zA-Z_])/g;
            let match;
            while ((match = regex.exec(text)) !== null) {
                const start = document.positionAt(match.index);
                const end = document.positionAt(match.index + match[0].length);
                const range = new vscode.Range(start, end);
                if (match[1]) {
                    const hex = match[1];
                    const r = parseInt(hex.slice(0, 2), 16) / 255;
                    const g = parseInt(hex.slice(2, 4), 16) / 255;
                    const b = parseInt(hex.slice(4, 6), 16) / 255;
                    const a = hex.length === 8 ? parseInt(hex.slice(6, 8), 16) / 255 : 1.0;
                    colors.push(new vscode.ColorInformation(range, new vscode.Color(r, g, b, a)));
                } else if (match[2]) {
                    const rgb = MC_PALETTE[match[2].toLowerCase()];
                    if (rgb) {
                        colors.push(new vscode.ColorInformation(
                            range,
                            new vscode.Color(rgb[0] / 255, rgb[1] / 255, rgb[2] / 255, 1.0)
                        ));
                    }
                }
            }
            return colors;
        },

        provideColorPresentations(color, ctx) {
            const hexRgb = `#${toHex2(color.red)}${toHex2(color.green)}${toHex2(color.blue)}`;
            const hexRgba = `${hexRgb}${toHex2(color.alpha)}`;
            const label = color.alpha < 0.999 ? hexRgba : hexRgb;
            const pres = new vscode.ColorPresentation(label);
            pres.textEdit = new vscode.TextEdit(ctx.range, label);
            return [pres];
        }
    };

    context.subscriptions.push(
        vscode.languages.registerColorProvider(
            [{ language: 'lyntra' }, { pattern: '**/*.lyn' }, { pattern: '**/*.lyntra' }],
            colorProvider
        )
    );
}

function deactivate() {}

module.exports = { activate, deactivate };
